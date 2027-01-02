package dev.nostafobic.qefto.phonecopy

import android.content.Context
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudIndex
import dev.nostafobic.qefto.cloud.CloudNode
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.cloud.named
import dev.nostafobic.qefto.cloud.resume
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/*
 * 3.0.0 (docs/v3/06-restore.md): the phones in the cloud, as a new phone sees them: what each has, how much of it is in an
 * account this phone isn't signed in to, and where its folders were.
 */

/** One kind of an older phone: how many there are, or the account they're in where this phone isn't signed in to it. */
@Immutable
data class Coming(val count: Int, val where: String = "") { val here: Boolean get() = where.isEmpty() && count > 0 }

/** A backed-up folder of an older phone. [path]: where it was, from the top of the phone's storage. [files], [bytes]: what comes down; photos and videos stay in the cloud. */
@Immutable
data class OldFolder(val name: String, val path: String, val files: Int, val bytes: Long) {
    /** WhatsApp reads its chats and pictures from its own folder, so that one comes down whole. */
    val whole: Boolean get() = isWhole(path)
    companion object { fun isWhole(path: String) = PhoneFacts.WHATSAPPS.any { path == it } }
}

/** A phone in the cloud. [missing]: accounts that hold something of it and aren't signed in here. */
@Immutable
data class OldPhone(val id: String, val label: String, val last: Long, val needs: Int = 1, val pieces: Map<Piece, Coming> = emptyMap(), val missing: List<String> = emptyList(), val folders: List<OldFolder> = emptyList(),
    /** It comes from an emergency file: no account, and its photos come down too ([photoBytes]). */ val file: Boolean = false, val photoBytes: Long = 0L,
    /** What the phone is, where its [label] is a name somebody gave it. */ val model: String = "") {
    /** What stands under its name: the model, unless that is its name. */
    val kind: String get() = model.takeIf { it != label }.orEmpty()
    fun has(piece: Piece): Boolean = pieces[piece]?.here == true
    /** Written by a newer Qefto than this one. */
    val newer: Boolean get() = needs > PhoneSets.FORMAT
    val bytes: Long get() = folders.sumOf { it.bytes }
}

/** An account on this phone with its file list, or an open emergency [file]; [engine] is null while an account can't be reached. */
internal class Place(val name: String, val index: CloudIndex, val engine: CloudEngine?, val account: String = "", val file: EmergencyPlace? = null) {
    /** Its files can be read now. */
    val awake: Boolean get() = engine != null || file != null
    suspend fun read(node: CloudNode, to: java.io.OutputStream) { if (file != null) file.read(node, to) else engine!!.download(node, to) }
    suspend fun bytes(node: CloudNode): ByteArray = java.io.ByteArrayOutputStream().also { read(node, it) }.toByteArray()
}

internal object OldPhones {
    private val cards = ConcurrentHashMap<String, PhoneCard>()

    private val state = kotlinx.coroutines.flow.MutableStateFlow<List<OldPhone>?>(null)
    /** The phones as they were last looked at; null before the first look. */
    val known: kotlinx.coroutines.flow.StateFlow<List<OldPhone>?> = state
    suspend fun refresh(context: Context) { state.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { look(places(context)) } }
    internal fun setForTest(phones: List<OldPhone>?) { state.value = phones }

    /** Qefto came here in the last days and backs nothing up yet: a new phone, or one that was reset. */
    fun looksNew(context: Context, now: Long = System.currentTimeMillis()): Boolean = !SwitchBook.get(context).setUp && CameraBackup.settings(context).folders.isEmpty() &&
        runCatching { now - context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime < TimeUnit.DAYS.toMillis(NEW_DAYS) }.getOrDefault(false)
    private const val NEW_DAYS = 3L

    /** The accounts as they are now, without waking any. */
    fun places(context: Context): List<Place> = CloudAccounts.all(context).map { Cloud.of(context, it) }.mapNotNull { c -> c.knownIndex()?.let { Place(c.named, it, c.engine, c.accountId) } }

    /** The accounts awake, for bringing something back. */
    suspend fun awake(context: Context): List<Place> = CloudAccounts.all(context).map { Cloud.of(context, it) }.mapNotNull { c ->
        if (c.engine == null) { c.resume(); c.awaitReady(60_000) }
        c.knownIndex()?.let { Place(c.named, it, c.engine, c.accountId) }
    }

    /** Every phone these accounts know, the one copied last first. */
    suspend fun look(places: List<Place>): List<OldPhone> {
        val ids = places.flatMap { p -> PhoneSets.all(p.index).map { it.id } }.distinct()
        return ids.map { one(places, it) }.sortedByDescending { it.last }
    }

    suspend fun one(places: List<Place>, id: String): OldPhone {
        places.firstNotNullOfOrNull { it.file }?.let { return it.phone() }
        val sets = places.mapNotNull { p -> PhoneSets.of(p.index, id)?.let { p to it } }
        val card = sets.sortedByDescending { it.second.last }.firstNotNullOfOrNull { (p, set) -> card(p, set) }
        // An account that holds this phone's set is here whatever it's called by now; a name can change, or not be known yet.
        val names = places.mapTo(HashSet()) { it.name }
        val missing = card?.with.orEmpty().filter { it !in names }.takeIf { sets.size <= card?.with.orEmpty().size }.orEmpty()
        fun elsewhere(key: String): String = card?.where?.get(key)?.takeIf { all -> all.isNotEmpty() && all.all { it in missing } }?.first().orEmpty()
        val pieces = LinkedHashMap<Piece, Coming>()
        for (kind in CopyKind.entries) {
            val newest = sets.mapNotNull { it.second.newest[kind] }.maxByOrNull { it.at }
            val away = elsewhere(kind.key)
            if (newest != null) pieces[kind.piece] = Coming(newest.count) else if (away.isNotEmpty()) pieces[kind.piece] = Coming(0, away)
        }
        val files = files(places, card)
        val folders = (card?.folders ?: files.map { it.folder }.distinct()).map { path ->
            files.filter { it.folder == path && (it.down || OldFolder.isWhole(path)) }.let { down -> OldFolder(path.substringAfterLast('/'), path, down.size, down.sumOf { it.node.size }) } }
        val photos = files.count { it.picture }
        val photosAway = elsewhere("photos"); val foldersAway = elsewhere("folders")
        if (photos > 0) pieces[Piece.Photos] = Coming(photos) else if (photosAway.isNotEmpty()) pieces[Piece.Photos] = Coming(0, photosAway)
        if (files.isNotEmpty() && folders.isNotEmpty()) pieces[Piece.Folders] = Coming(folders.size) else if (foldersAway.isNotEmpty()) pieces[Piece.Folders] = Coming(0, foldersAway)
        val first = sets.maxByOrNull { it.second.last }?.second
        return OldPhone(id, first?.label ?: card?.label.orEmpty(), sets.maxOfOrNull { it.second.last } ?: 0L, sets.maxOfOrNull { it.second.needs } ?: 1, pieces, missing, folders, model = card?.model.orEmpty())
    }

    private suspend fun card(place: Place, set: PhoneSet): PhoneCard? {
        val node = PhoneSets.cardNode(place.index, set) ?: return null
        cards[node.id]?.let { return it }
        return try { PhoneSets.card(place.engine ?: return null, set)?.also { cards[node.id] = it } } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }

    /** A file of a backed-up folder: [folder] as its phone had it, [inside] its path in there, [modified] as it was. [here]: from an emergency file, [photo] one of its photos and videos. */
    class OldFile(val place: Place, val node: CloudNode, val folder: String, val inside: String, val modified: Long, private val here: Boolean = false, val photo: Boolean = false) {
        val picture: Boolean get() = node.kind == CloudNode.Kind.Image || node.kind == CloudNode.Kind.Video
        /** Comes down by itself: photos and videos stay in the cloud, and show from there. */
        val down: Boolean get() = here || !picture
        /** Where it belongs under [root]; null for a path that leads anywhere else. */
        fun target(root: File): File? {
            val top = root.toPath().normalize().resolve(folder).normalize()
            val to = top.resolve(inside).normalize()
            return to.toFile().takeIf { top.startsWith(root.toPath().normalize()) && (here && folder.isEmpty() || top != root.toPath().normalize()) && to.startsWith(top) && to != top }
        }
    }

    /** The files of [card]'s folders in these accounts, each in its newest version. Without a card that says more, every backed-up folder counts. */
    fun files(places: List<Place>, card: PhoneCard?): List<OldFile> {
        val paths = card?.folders?.associateBy { it.substringAfterLast('/') }
        val newest = HashMap<String, OldFile>()
        for (place in places) for (node in place.index.all()) {
            val key = node.source?.takeIf { it.startsWith("dir:") && !node.folder } ?: continue
            val at = key.substringAfterLast(':').toLongOrNull() ?: continue
            val path = key.removePrefix("dir:").substringBeforeLast(':').substringBeforeLast(':')
            val name = path.substringBefore('/'); val inside = path.substringAfter('/', "")
            if (inside.isEmpty()) continue
            val folder = if (paths == null) KNOWN[name] ?: name else paths[name] ?: continue
            if (newest[path].let { it == null || it.modified < at }) newest[path] = OldFile(place, node, folder, inside, at)
        }
        return newest.values.sortedBy { it.folder + "/" + it.inside }
    }

    /** The files of phone [id] that come down, without the folders in [skip]. */
    suspend fun down(places: List<Place>, id: String, skip: Set<String>): List<OldFile> {
        places.firstNotNullOfOrNull { it.file }?.let { f -> return f.files.filter { !it.photo && it.folder !in skip } }
        val card = places.mapNotNull { p -> PhoneSets.of(p.index, id)?.let { p to it } }.firstNotNullOfOrNull { (p, set) -> card(p, set) }
        return files(places, card).filter { (it.down || OldFolder.isWhole(it.folder)) && it.folder !in skip }
    }

    /** Where a phone keeps its usual folders, for a copy that doesn't say. */
    private val KNOWN = mapOf("Camera" to "DCIM/Camera", "Screenshots" to "Pictures/Screenshots", "WhatsApp" to PhoneFacts.WHATSAPPS[0], "WhatsApp Business" to PhoneFacts.WHATSAPPS[1],
        "WhatsApp Images" to PhoneFacts.WHATSAPPS[0] + "/Media/WhatsApp Images", "Telegram" to "Pictures/Telegram")
}
