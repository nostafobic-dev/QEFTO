package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.net.Uri
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudDamagedException
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudIndex
import dev.nostafobic.qefto.cloud.CloudNode
import dev.nostafobic.qefto.cloud.CloudSource
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.files.PhoneFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the cloud knows of the emergency files that were made (docs/v3/07-emergency-file.md › The hash in your cloud): when, how
 * many pieces, and the hash of the list. It proves later that a file is the right one and that there's no newer one. The whole
 * note is in its entry in the cloud's encrypted list, so it's there as soon as the list is.
 */
internal object EmergencyNotes {
    class Note(val file: String, val phone: String, val at: Long, val pieces: Int, val sha: String)
    private const val FOLDER = "Emergency files"
    private const val MARK = "emergency:"
    private val one = Mutex()

    fun of(node: CloudNode): Note? = node.source?.takeIf { it.startsWith(MARK) }?.removePrefix(MARK)?.split(':')?.takeIf { it.size == 5 }?.let { p -> Note(p[0], p[1], p[2].toLongOrNull() ?: return null, p[3].toIntOrNull() ?: return null, p[4]) }
    fun all(index: CloudIndex): List<Note> = index.all().mapNotNull(::of)

    suspend fun put(engine: CloudEngine, f: MadeFile) {
        if (all(engine.index).any { it.file == f.id && it.sha == f.sha }) return
        val root = engine.index.children(CloudIndex.ROOT).firstOrNull { it.folder && it.name == PhoneSets.FOLDER } ?: engine.makeFolder(CloudIndex.ROOT, PhoneSets.FOLDER, encrypted = true)
        if (!engine.encrypts(root.id)) return
        val folder = engine.index.children(root.id).firstOrNull { it.folder && it.name == FOLDER } ?: engine.makeFolder(root.id, FOLDER, encrypted = true)
        val bytes = JSONObject().put("v", 1).put("file", f.id).put("phone", f.phone).put("at", f.at).put("pieces", f.pieces).put("list", f.sha).toString().toByteArray()
        engine.upload(CloudSource("${SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date(f.at))}.json", bytes.size.toLong(), "application/json", f.at, { ByteArrayInputStream(bytes) }, source = "$MARK${f.id}:${f.phone}:${f.at}:${f.pieces}:${f.sha}"), folder.id)
    }

    /** Sends the notes the cloud doesn't have yet, if it's open now; those made without the internet follow this way. It never wakes the cloud, and a failure waits for the next time. */
    suspend fun send(context: Context) {
        if (EmergencyBook.get(context).notes.isEmpty()) return
        val cloud = Cloud.of(context, SwitchBook.account(context))
        val engine = cloud.engine ?: return
        one.withLock {
            for (f in EmergencyBook.get(context).notes) try {
                put(engine, f)
                EmergencyBook.update(context) { s -> s.copy(notes = s.notes.filter { it.id != f.id }) }
                cloud.changed()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { QeftoLog.w("emergency", "Its note waits: ${e.javaClass.simpleName}"); return }
        }
    }

    enum class Match { /** It's the file that was made, to the letter. */ Same, /** The cloud knows this file with another list. */ Other, /** No note, or no cloud to ask. */ Unknown }
    class Answer(val match: Match, /** A file of the same phone that was made later. */ val newer: Long = 0L)

    fun compare(notes: List<Note>, list: EmergencyFile.Listing, sha: String): Answer {
        val mine = notes.filter { it.file == list.id }
        return Answer(if (mine.isEmpty()) Match.Unknown else if (mine.any { it.sha == sha }) Match.Same else Match.Other, notes.filter { it.phone == list.card.id && it.file != list.id && it.at > list.at }.maxOfOrNull { it.at } ?: 0L)
    }

    /** Every note the accounts on this phone know, also without the internet. */
    fun known(context: Context): List<Note> = CloudAccounts.all(context).flatMap { id -> Cloud.of(context, id).knownIndex()?.let(::all).orEmpty() } +
        EmergencyBook.get(context).let { s -> (s.notes + listOfNotNull(s.last)).map { Note(it.id, it.phone, it.at, it.pieces, it.sha) } }
}

/** Where a file that's being opened lies. Written down, so that bringing back can go on after a stop. */
internal class Address(val kind: String, val at: String, val folder: String = "") {
    fun shelf(context: Context): Shelf = when (kind) { TREE -> TreeShelf(context, Uri.parse(at), folder); ZIP -> if (at.startsWith("/")) ZipReading(ChannelBytes(java.io.FileInputStream(at).channel)) else Drives.zip(context, Uri.parse(at)); else -> FolderShelf(File(at)) }
    fun json(): JSONObject = JSONObject().put("kind", kind).put("at", at).put("folder", folder)
    companion object { const val TREE = "tree"; const val ZIP = "zip"; const val DIR = "dir"; fun read(o: JSONObject) = Address(o.getString("kind"), o.getString("at"), o.optString("folder")) }
}

/**
 * An open emergency file as a place a phone comes back from: what [Restore] reads is the same as in the cloud, with its own
 * list ([index]) and its own way to a file's content ([read]). Its photos come down too: here nothing waits in a cloud.
 */
internal class EmergencyPlace(val reader: EmergencyReader) {
    private val list = reader.list
    private val id = list.card.id
    private val items = HashMap<String, EmergencyFile.Item>()
    val index: CloudIndex
    val place: Place
    /** The phone's files, photos and the rest. */
    val files: List<OldPhones.OldFile>

    init {
        val folder = CloudNode("$MARK:phone", CloudIndex.ROOT, "${list.card.label} · ${id.take(4).uppercase(Locale.ROOT)}", folder = true, encrypted = true)
        val nodes = arrayListOf(folder, CloudNode("$MARK:card", folder.id, "phone.json", folder = false, encrypted = true, source = PhoneSets.mark(id, "card", list.at, list.card.needs)))
        val paths = ArrayList<Pair<CloudNode, String>>()
        list.items.forEachIndexed { i, item ->
            fun node(source: String?) = CloudNode("$MARK:$i", folder.id, item.name.substringAfterLast('/'), folder = false, encrypted = true, size = item.size, modified = item.modified, source = source).also { items[it.id] = item }
            when (item.kind) {
                EmergencyFile.CONTACTS, EmergencyFile.CALLS, EmergencyFile.APPS -> nodes += node(PhoneSets.mark(id, item.kind, list.at, item.count))
                EmergencyFile.APP -> nodes += node(item.mark)
                EmergencyFile.FILE -> paths += node(null) to item.name
            }
        }
        index = CloudIndex.of(0L, nodes)
        place = Place(list.card.label, index, null, file = this)
        files = paths.map { (node, path) -> val f = EmergencyContent.folder(path); OldPhones.OldFile(place, node, f, if (f.isEmpty()) path else path.removePrefix("$f/"), node.modified, here = true, photo = EmergencyContent.picture(path)) }
    }

    fun holds(node: CloudNode): Boolean = node.id in items

    suspend fun read(node: CloudNode, to: OutputStream, told: (Long, Long) -> Unit = { _, _ -> }) = withContext(Dispatchers.IO) {
        val item = items[node.id] ?: throw CloudDamagedException("It isn't in this file.")
        // A long video can be stopped in the middle, not only after it.
        reader.read(item, to) { ensureActive(); told(it, item.size) }
    }

    /** What's in it, as the offer and the pages of a phone that comes back show it. */
    fun phone(): OldPhone {
        val photos = files.filter { it.photo }
        val folders = files.filter { !it.photo }.groupBy { it.folder }.map { (path, some) -> OldFolder(path.substringAfterLast('/'), path, some.size, some.sumOf { it.node.size }) }.sortedBy { it.path }
        fun of(kind: String) = list.items.firstOrNull { it.kind == kind }?.count ?: 0
        return OldPhone(id, list.card.label, list.at, list.card.needs, mapOf(Piece.Photos to photos.size, Piece.Contacts to of(EmergencyFile.CONTACTS), Piece.Calls to of(EmergencyFile.CALLS), Piece.Apps to of(EmergencyFile.APPS), Piece.Folders to folders.size)
            .filterValues { it > 0 }.mapValues { Coming(it.value) }, folders = folders, file = true, photoBytes = photos.sumOf { it.node.size })
    }

    companion object { const val MARK = "emergency-file" }
}

/** The emergency file that's open: while its plan is shown, and while a phone comes back from it. */
internal object EmergencyOpen {
    @Volatile private var open: Pair<String, EmergencyPlace>? = null
    val now: EmergencyPlace? get() = open?.second
    private val one = Mutex()

    /** What [RestoreState.file] keeps, so that it can go on: where the file is, and its key sealed for this phone. Android lets go of a picked place when Qefto is closed, so it's asked to keep it ([Lease]). */
    fun ticket(context: Context, address: Address, key: ByteArray): String = address.json().put("key", EmergencyBook.seal(context, key)).put("leased", Lease.take(context, address.at, write = false)).toString()

    /** Whether [ticket]'s file is on something that can be pulled out. */
    fun drive(ticket: String): Boolean = runCatching { Address.read(JSONObject(ticket)).let { it.kind == Address.TREE && android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(it.at)).substringBefore(':') !in setOf("primary", "home") } }.getOrDefault(false)

    fun hold(ticket: String, place: EmergencyPlace) { if (open?.second !== place) open?.second?.reader?.close(); open = ticket to place }

    /** The file of [ticket], opened anew where Qefto was closed since. Throws [EmergencyException] where it isn't there. */
    suspend fun place(context: Context, ticket: String): EmergencyPlace = one.withLock {
        open?.takeIf { it.first == ticket }?.let { return it.second }
        withContext(Dispatchers.IO) {
            val o = JSONObject(ticket)
            val key = EmergencyBook.open(context, o.getString("key")) ?: throw EmergencyException(EmergencyException.Why.Damaged)
            val shelf = try { Address.read(o).shelf(context) } catch (e: EmergencyException) { throw e } catch (e: Exception) { throw EmergencyException(EmergencyException.Why.Gone) }
            EmergencyPlace(EmergencyFile.open(EmergencyFile.find(shelf), key)).also { hold(ticket, it) }
        }
    }

    /** Nothing more comes from it. */
    fun close(context: Context, ticket: String = "") {
        open?.second?.reader?.close(); open = null
        if (ticket.isNotEmpty()) runCatching { JSONObject(ticket).let { o -> if (o.optBoolean("leased")) Lease.giveBack(context, o.getString("at"), write = false) } }
    }
}
