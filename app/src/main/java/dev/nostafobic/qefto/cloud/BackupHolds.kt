// The folder backup's pause (N-456): which of its jobs are held, kept on this phone, and how far a pass is over all its cards.
// Beside CameraBackup.kt, which asks here; see docs/SKELETON.md › 4.

package dev.nostafobic.qefto.cloud

import android.content.Context
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.QeftoLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A job of the folder backup (one folder, the camera roll's, or the apps' files) that someone paused: no pass sends anything of it
 * until it goes on, by hand or after [UploadJournals.RETENTION_MS]. What's told here is how it stood, for its card after Qefto was
 * closed in between. [released]: it goes on, and the next pass hasn't listed its files yet.
 */
@Immutable
internal data class Held(val job: String, val title: String, val account: String, val batch: String, val at: Long,
    val files: Int, val got: Int, val bytes: Long, val done: Long, val released: Boolean = false)

internal object BackupHolds {
    /** The jobs that aren't a folder's path. */
    const val CAMERA = "camera"
    const val APPS = "apps"

    private val state = MutableStateFlow<Map<String, Held>?>(null)
    private val shown = MutableStateFlow<Map<String, Held>>(emptyMap())
    /** What's paused, and what goes on but isn't listed yet, by job. */
    val all: StateFlow<Map<String, Held>> = shown.asStateFlow()

    /** Which job a card's [batch] is: "backup-<when>-<folder>", "backup-<when>" and "apps-<when>" ([CameraBackup]). */
    fun jobOf(batch: String): String? = when {
        batch.startsWith("apps-") -> APPS
        batch.startsWith("backup-") -> batch.removePrefix("backup-").let { rest -> if ('-' in rest) rest.substringAfter('-') else CAMERA }
        else -> null
    }

    private fun prefs(context: Context) = context.getSharedPreferences("qefto.camera", Context.MODE_PRIVATE)

    /** What this phone keeps of it, read once. */
    fun load(context: Context): Map<String, Held> = state.value ?: synchronized(this) {
        state.value ?: read(prefs(context).getString("held", null)).also { state.value = it; shown.value = it }
    }

    fun isHeld(context: Context, job: String): Boolean = load(context)[job]?.released == false

    private fun change(context: Context, block: (Map<String, Held>) -> Map<String, Held>) = synchronized(this) {
        val now = block(load(context))
        if (now == state.value) return
        state.value = now; shown.value = now
        val kept = now.values.filter { !it.released }
        prefs(context).edit().apply { if (kept.isEmpty()) remove("held") else putString("held", write(kept)) }.apply()
    }

    fun hold(context: Context, held: List<Held>) = change(context) { it + held.associateBy { h -> h.job } }

    /** They go on with the next pass; until it has listed them their cards stay as they are, and wait their turn. */
    fun release(context: Context, jobs: Collection<String>) = change(context) { all -> all.mapValues { (job, h) -> if (job in jobs) h.copy(released = true) else h } }

    /** Forgotten for good: turned off, or listed again by a pass. */
    fun forget(context: Context, jobs: Collection<String>) = change(context) { it - jobs.toSet() }

    /** The card a job had when it was paused, which it goes on in. */
    fun batchOf(context: Context, job: String): String? = load(context)[job]?.batch

    /** Those paused for longer than a paused upload is kept go on by themselves: nobody is left without a backup by a tap long ago. */
    fun releaseOld(context: Context, now: Long = System.currentTimeMillis()) {
        val old = load(context).values.filter { !it.released && now - it.at > UploadJournals.RETENTION_MS }.map { it.job }
        if (old.isEmpty()) return
        QeftoLog.i("backup", "${old.size} paused backup(s) go on after a week")
        release(context, old)
    }

    /** Whether the journal of an upload read [from] ("backup:<key>") is a held job's: its parts stay until that goes on. */
    fun holds(context: Context, from: String): Boolean = load(context).values.any { h ->
        when (h.job) {
            CAMERA -> from.startsWith("backup:cam:")
            APPS -> from.startsWith("backup:phone:")
            else -> from.startsWith("backup:dir:${File(h.job).name}/")
        }
    }

    internal fun write(all: Collection<Held>): String = JSONArray(all.map { h ->
        JSONObject().put("job", h.job).put("title", h.title).put("account", h.account).put("batch", h.batch).put("at", h.at)
            .put("files", h.files).put("got", h.got).put("bytes", h.bytes).put("done", h.done)
    }).toString()

    internal fun read(text: String?): Map<String, Held> = if (text == null) emptyMap() else runCatching {
        val all = JSONArray(text)
        (0 until all.length()).map { all.getJSONObject(it) }.associate { j ->
            j.getString("job") to Held(j.getString("job"), j.getString("title"), j.getString("account"), j.getString("batch"), j.getLong("at"),
                j.optInt("files"), j.optInt("got"), j.optLong("bytes"), j.optLong("done"))
        }
    }.getOrDefault(emptyMap())

    internal fun reset() { state.value = null; shown.value = emptyMap() }
}

/** How far the cards of a pass are together. [files]: all but those left out; [got]: those that are in, [gone]: those that are over, either way. */
internal data class Tally(val files: Int, val got: Int, val gone: Int, val bytes: Long, val done: Long)

/**
 * Every card of the pass that goes now, added up: each folder that has a file going or waiting, with what it sent already. The
 * ring, the notification and the page's first line all say this, and the cards below say the same one by one (N-456).
 */
internal fun tally(rows: Sequence<CloudTransfer>, queue: List<CameraBackup.Queued>, held: Map<String, Held>): Tally? {
    fun goes(batch: String) = BackupHolds.jobOf(batch).let { it == null || held[it]?.released != false }
    val batches = HashSet<String>()
    queue.forEach { if (it.batch !in batches && goes(it.batch)) batches += it.batch }
    val mine = rows.filter { it.backup }.toList()
    mine.forEach { if (it.going && it.batch !in batches) batches += it.batch }
    if (batches.isEmpty()) return null
    var files = 0; var got = 0; var gone = 0; var bytes = 0L; var done = 0L
    for (q in queue) if (q.batch in batches) { files++; bytes += q.size.coerceAtLeast(0) }
    for (t in mine) if (t.batch in batches) {
        val size = t.total.coerceAtLeast(0)
        files++; bytes += size
        when (t.state) {
            CloudTransfer.State.Done -> { got++; gone++; done += size }
            CloudTransfer.State.Failed -> gone++
            else -> done += t.done.coerceIn(0, size)
        }
    }
    return Tally(files, got, gone, bytes, done)
}

/** [this] with the whole pass's numbers instead of its own count; as it is when no card of it is listed yet. */
internal fun CameraBackup.Pass.over(tally: Tally?, sending: Long): CameraBackup.Pass =
    if (tally == null) this else copy(index = tally.gone, count = tally.files, before = (tally.done - sending).coerceAtLeast(0), bytes = tally.bytes)
