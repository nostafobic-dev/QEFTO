// Cloud › uploads that are paused (N-456): what sends a row again, and the list of paused ones kept on this phone.
// Part of Cloud (Cloud.kt holds its state); see docs/SKELETON.md › 4.

package dev.nostafobic.qefto.cloud

import android.content.Intent
import android.net.Uri
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.design.msg
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What sends an upload's row again, without the cloud's or the Safe's engine: that is asked for anew each time
 * ([Cloud.engineFor]), so nothing is ever encrypted with a key that has been wiped since (the Safe locked in between).
 */
internal class Again(
    val space: CloudSpace, val parent: String,
    /** Where the file is read: "file:<path>" or "uri:<address>", as in its journal ([UploadJournals]). */ val from: String,
    val name: String,
    /** beta97: the cloud's own copy of it, which moves here instead. */ val twin: String? = null,
    /** Told once how it ended. Not at a pause or a failure: it may still go on. */
    val after: (End) -> Unit = {},
) {
    /** [Twin]: the cloud had the same file already. [Gone]: it won't come any more (stopped, or taken off the list). */
    enum class End { Stored, Twin, Gone }
    /** Android lets Qefto read it after a restart too, asked for at the pause ([Cloud.keepReading]); given back once the row is over. */
    @Volatile var grant = false
}

/**
 * The paused uploads of one account, in one small file, so they're still listed after Qefto was closed. Only what it takes to
 * show them and to find the file and its journal again; the keys are in the journals, sealed.
 */
internal class PausedUploads(private val file: File) {
    class Kept(val row: CloudTransfer, val space: CloudSpace, val parent: String, val from: String, val grant: Boolean = false)

    private val lock = Any()
    private var list: LinkedHashMap<String, Kept>? = null
    /** Changes are written one after the other, the newest state each time. */
    private val writing = Any()

    private fun loaded(): LinkedHashMap<String, Kept> = list ?: read(file).associateByTo(LinkedHashMap()) { it.row.id }.also { list = it }

    fun all(): List<Kept> = synchronized(lock) { loaded().values.toList() }
    fun find(space: CloudSpace, parent: String, from: String) = all().firstOrNull { it.space == space && it.from == from && it.parent == parent }

    /** False when that changes nothing. Call [save] after, off the main thread. */
    fun put(kept: List<Kept>): Boolean = synchronized(lock) { kept.forEach { loaded()[it.row.id] = it }; kept.isNotEmpty() }
    fun granted(ids: Set<String>) = synchronized(lock) { loaded().replaceAll { id, k -> if (id in ids) Kept(k.row, k.space, k.parent, k.from, grant = true) else k } }
    fun remove(ids: Collection<String>): Boolean = synchronized(lock) { ids.count { loaded().remove(it) != null } > 0 }
    fun forget() { synchronized(lock) { list = LinkedHashMap() }; save() }

    fun save() = synchronized(writing) {
        val now = all()
        runCatching {
            if (now.isEmpty()) { file.delete(); return@runCatching }
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".tmp")
            temp.writeText(JSONObject().put("v", 1).put("uploads", JSONArray(now.map(::encode))).toString())
            if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
        }.onFailure { QeftoLog.w("cloud", "The paused uploads' list couldn't be kept: ${it.javaClass.simpleName}") }
        Unit
    }

    private fun encode(k: Kept): JSONObject = JSONObject().put("id", k.row.id).put("name", k.row.name).put("done", k.row.done).put("total", k.row.total)
        .put("batch", k.row.batch).put("title", k.row.title).put("at", k.row.over)
        .put("space", k.space.journalKey).put("parent", k.parent).put("from", k.from).put("grant", k.grant)

    companion object {
        const val FOLDER = "cloud-paused"
        const val FILE = "paused.json"

        internal fun read(file: File): List<Kept> = runCatching {
            val rows = JSONObject(file.readText()).getJSONArray("uploads")
            (0 until rows.length()).mapNotNull { i ->
                runCatching {
                    val j = rows.getJSONObject(i)
                    val space = if (j.getString("space") == CloudSpace.Safe.journalKey) CloudSpace.Safe else CloudSpace.Cloud
                    Kept(CloudTransfer(j.getString("id"), j.getString("name"), upload = true, done = j.optLong("done"), total = j.optLong("total", -1),
                        state = CloudTransfer.State.Paused, batch = j.optString("batch"), title = j.optString("title"), safe = space == CloudSpace.Safe,
                        over = j.getLong("at")), space, j.getString("parent"), j.getString("from"), j.optBoolean("grant"))
                }.getOrNull()
            }
        }.getOrDefault(emptyList())

        /** Where the paused uploads in [folder] are read from, so the copies other apps shared stay ([dev.nostafobic.qefto.StorageTidy]). */
        fun sources(folder: File): Set<String> = read(File(folder, FILE)).mapTo(HashSet()) { it.from }
    }
}

/** Puts the paused rows on this phone's list (with what sends them again), or takes [gone] off it. */
internal fun Cloud.keepPaused(rows: List<CloudTransfer> = emptyList(), gone: Collection<String> = emptyList()) {
    val more = rows.mapNotNull { row -> retries[row.id]?.let { PausedUploads.Kept(row, it.space, it.parent, it.from, it.grant) } }
    val changed = paused.put(more) or paused.remove(gone)
    if (changed) scope.launch { paused.save(); if (paused.all().isEmpty()) dev.nostafobic.qefto.RunningNotices.goesOn(context) }
}

/**
 * The paused uploads of an earlier run come back into the list, those of [space] (the Safe's once it's open). One that has
 * waited for more than [UploadJournals.RETENTION_MS] goes, and its parts with it; so do the parts of one whose file can't be
 * read any more, and its row says that.
 */
internal suspend fun Cloud.restorePaused(space: CloudSpace) {
    val engine = engineFor(space) ?: return
    val shown = transferState.value.mapTo(HashSet()) { it.id }
    val now = System.currentTimeMillis()
    val earlier = paused.all().filter { it.space == space && it.row.id !in shown }
    if (earlier.isEmpty()) return
    val (fresh, late) = earlier.partition { now - it.row.over <= UploadJournals.RETENTION_MS }
    val (stay, gone) = fresh.partition { readable(it.from, it.row.total) }
    stay.forEach { k -> retries[k.row.id] = Again(space, k.parent, k.from, k.row.name).apply { grant = k.grant } }
    val rows = stay.map { it.row } + gone.map { it.row.copy(state = CloudTransfer.State.Failed, done = 0, error = msg("The file isn't there any more, or Qefto may not read it.")) }
    // In front: they were there before whatever this run has begun.
    transferState.update { list -> rows.filter { row -> list.none { it.id == row.id } } + list }
    QeftoLog.i("cloud", "Paused uploads: ${stay.size} listed again, ${gone.size} can't be read any more, ${late.size} waited for too long")
    keepPaused(gone = (gone + late).map { it.row.id })
    for (k in gone + late) { abandon(engine, space, k.parent, k.from); finished(k.from, k.grant) }
}

/** Asks Android to let Qefto read the files of the paused [rows] after a restart too, where the app they're from allows that. */
internal fun Cloud.keepReading(rows: Collection<String>) {
    val asked = rows.mapNotNull { id -> retries[id]?.takeIf { !it.grant && it.from.startsWith("uri:") }?.let { id to it } }
    if (asked.isEmpty()) return
    val resolver = context.contentResolver
    val had = runCatching { resolver.persistedUriPermissions.mapTo(HashSet()) { it.uri } }.getOrDefault(emptySet())
    val given = asked.filter { (_, again) ->
        val uri = Uri.parse(again.from.removePrefix("uri:"))
        uri !in had && runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
    }
    given.forEach { (_, again) -> again.grant = true }
    paused.granted(given.mapTo(HashSet()) { it.first })
}

/** The upload of [from] is over for good: a copy made for it goes, and so does the leave to read it ([keepReading]). */
internal fun Cloud.finished(from: String, grant: Boolean) {
    dropSharedCopy(from)
    if (grant) runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(from.removePrefix("uri:")), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
}

/** Whether the file at [from] is still there, as long as it was ([size] below 0: not known; a row that has begun counts it as it's stored, encrypted). */
internal fun Cloud.readable(from: String, size: Long): Boolean = runCatching {
    fun same(now: Long?) = size < 0 || now != null && (now == size || CloudCrypto.encryptedSize(now) == size)
    when {
        from.startsWith("file:") -> File(from.removePrefix("file:")).let { it.isFile && same(it.length()) }
        from.startsWith("uri:") -> Uri.parse(from.removePrefix("uri:")).let { uri -> same(size(uri)) &&
            context.contentResolver.openInputStream(uri)?.use { true } == true }
        else -> false
    }
}.getOrDefault(false)

/** The file at [from] as an upload called [name]. */
internal fun Cloud.sourceAt(from: String, name: String): CloudSource =
    if (from.startsWith("file:")) fileSource(File(from.removePrefix("file:"))) else source(Uri.parse(from.removePrefix("uri:")), name)
