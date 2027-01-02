// Cloud › the transfer list: jobs, stop, retry, uploads carried on after QEFTO closed, duplicates,
// Bring back and this phone's backups. Part of Cloud (Cloud.kt holds its state); see docs/SKELETON.md › 4.

package dev.nostafobic.qefto.cloud

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import dev.nostafobic.qefto.PictureMemory
import dev.nostafobic.qefto.PreviewSize
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.design.msg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import dev.nostafobic.qefto.cloud.Cloud.Twin

/**
 * Runs a transfer of [rows] on QEFTO's scope, stopped by Stop all. One that touches the Safe ([safe]) is also
 * stopped when the Safe locks (see [dropSafeKey]).
 */
internal fun Cloud.transferJob(rows: List<String>, safe: Boolean, block: suspend CoroutineScope.() -> Unit) {
    val job = scope.launch(block = block)
    jobs += job
    if (safe) { val entry = job to rows; safeJobs += entry; job.invokeOnCompletion { safeJobs.remove(entry) } }
    job.invokeOnCompletion { jobs.remove(job) }
}

/**
 * beta88: forgets the Safe's key. The Safe's engine encrypts with this very array, so it is never wiped while a
 * transfer into or out of the Safe still runs: before, one carried on with an all-zero key. The owner chose "finish,
 * then forget": the Safe's screen locks at once, transfers already running finish with the key they started with
 * (sending their previews and saving the Safe's list), and then it's wiped. [stop] (the Safe being reset) stops
 * them instead. Nothing new can be opened from the Safe until it's unlocked again.
 */
internal fun Cloud.dropSafeKey(engine: CloudEngine?, stop: Boolean) {
    val key = safeKey ?: return
    safeKey = null
    if (safeJobs.none { it.first.isActive }) { key.fill(0); return }
    if (stop) {
        // rc15: the Safe being reset: its uploads' parts go, not kept to carry on from.
        UploadStops.byUser()
        val running = safeJobs.filter { it.first.isActive }
        val rows = running.flatMap { it.second }.toSet()
        // rc7: stopped rows go (they aren't failures).
        transferState.update { list ->
            list.filterNot { it.id in rows && (it.state == CloudTransfer.State.Waiting || it.state == CloudTransfer.State.Running) }
        }
        running.forEach { it.first.cancel() }
    }
    scope.launch {
        // Jobs a running one starts (a folder's files) are waited for too.
        while (true) {
            val active = safeJobs.filter { it.first.isActive }
            if (active.isEmpty()) break
            active.forEach { it.first.join() }
        }
        if (!stop && engine != null && safeEngine == null) {
            runCatching { if (engine.previewsWaiting()) engine.flushPreviews() }
                .onFailure { QeftoLog.w("safe", "The Safe's previews couldn't be sent after it locked", it) }
            saveSafeIndex(engine, key)
        }
        key.fill(0)
        settle()
    }
}

/** A note for a file whose content is already in [space], or null (beta18). Never stops an upload if the check fails. */
internal suspend fun Cloud.alreadyThere(engine: CloudEngine, space: CloudSpace, size: Long, open: () -> java.io.InputStream): String? {
    val twin = runCatching { engine.sameContent(size, open) }.getOrNull() ?: return null
    QeftoLog.i("cloud", "Skipped a file already in the cloud ($size bytes, same content as ${twin.id})")
    return msg("Same file already in {} ({}), skipped", location(space, twin), twin.name)
}

private val Cloud.sameContentPrefs get() = context.getSharedPreferences(place.name("qefto.cloud.same"), Context.MODE_PRIVATE)

/** Backup items skipped because their content was already in the cloud, so backups don't check them again. */
fun Cloud.knownSameContent(): Set<String> = sameContentPrefs.getStringSet("keys", emptySet()).orEmpty()

internal fun Cloud.rememberSameContent(key: String) = synchronized(sameContentPrefs) {
    sameContentPrefs.edit().putStringSet("keys", knownSameContent() + key).apply()
}

internal fun Cloud.duplicate(engine: CloudEngine, parent: String, name: String, size: Long) =
    engine.index.children(parent).any { !it.folder && it.name == name && it.size == size }

// ---------------------------------------------------------------------------------------------------------------
// beta96: uploads that carry on after QEFTO was closed, and Retry
// ---------------------------------------------------------------------------------------------------------------

/**
 * beta96 (owner: "make a reverse feature too"): downloads the files Free up space removed back to where they were,
 * each shown on Backup; one whose cloud copy is gone leaves the list. [done] gets how many came back.
 */
internal fun Cloud.bringBack(items: List<PhoneSpace.Freed>, done: (Int) -> Unit = {}) {
    val engine = engine ?: return
    CloudService.start(context)
    transferJob(emptyList(), false) {
        var back = 0
        val settled = HashSet<String>()
        for (item in items) {
            ensureActive()
            val node = engine.index.get(item.node)
            if (node == null) { settled += item.path; continue }
            val target = File(item.path)
            if (target.isFile && target.length() == node.size) { settled += item.path; back++; continue }
            runCatching {
                val cached = fetchToCache(node)
                withContext(Dispatchers.IO) {
                    target.parentFile?.mkdirs()
                    val temp = File(target.parentFile, ".qefto-${target.name}.part")
                    cached.copyTo(temp, overwrite = true)
                    if (!temp.renameTo(target)) { temp.delete(); error("Couldn't put ${node.name} back.") }
                    android.media.MediaScannerConnection.scanFile(context, arrayOf(target.path), null, null)
                }
            }.onSuccess { settled += item.path; back++ }
                .onFailure { e -> if (e is CancellationException) throw e; QeftoLog.w("cloud", "Bring back: ${e.javaClass.simpleName}") }
        }
        PhoneSpace.forget(context, place, settled)
        settle()
        withContext(Dispatchers.Main) { done(back) }
    }
}

/**
 * beta96 (owner: "make a button to delete all files from the cloud that are backed up from that particular phone"):
 * deletes [nodes] from the cloud: a folder whose files are all among them goes as one, the rest one by one. [done]
 * gets how many files went.
 */
fun Cloud.deletePhoneBackups(nodes: List<CloudNode>, done: (Int) -> Unit = {}) {
    val engine = engine ?: return
    transferJob(emptyList(), false) {
        val ids = nodes.map { it.id }.toHashSet()
        val index = engine.index
        fun files(folder: String) = index.descendants(folder).mapNotNull { index.get(it) }.filter { !it.folder }
        val whole = index.all().filter { it.folder && it.id != CloudIndex.ROOT }.filter { f -> files(f.id).let { it.isNotEmpty() && it.all { n -> n.id in ids } } }
        val outer = whole.filter { f -> whole.none { g -> g.id != f.id && index.isInside(f.id, g.id) } }
        val covered = outer.flatMap { files(it.id) }.map { it.id }.toHashSet()
        for (folder in outer) { ensureActive(); runCatching { engine.delete(folder.id) } }
        var gone = covered.count { index.get(it) == null }
        for (node in nodes) { ensureActive(); if (node.id !in covered && index.get(node.id) != null) runCatching { engine.delete(node.id) }.onSuccess { gone++ } }
        changed()
        withContext(Dispatchers.Main) { done(gone) }
    }
}

/**
 * beta97: the files of [folders] (as a folder upload takes them: hidden ones left out) whose exact content is already
 * in [space] somewhere: same size first, then the same SHA-256. For the question before the upload.
 */
suspend fun Cloud.folderTwins(folders: List<File>, space: CloudSpace = CloudSpace.Cloud): List<Twin> = withContext(Dispatchers.IO) {
    val engine = engineFor(space) ?: return@withContext emptyList()
    val bySize = engine.index.all().filter { !it.folder && it.size > 0 && it.sha256.isNotBlank() }.groupBy { it.size }
    if (bySize.isEmpty()) return@withContext emptyList()
    folders.flatMap { folder ->
        folder.walkTopDown().onEnter { it == folder || !it.name.startsWith(".") }.filter { it.isFile && !it.name.startsWith(".") && it.length() in bySize }.toList()
    }.mapNotNull { file ->
        ensureActive()
        val sha = runCatching {
            val digest = CloudCrypto.sha256()
            file.inputStream().use { input -> val b = ByteArray(1 shl 16); while (true) { val n = input.read(b); if (n < 0) break; digest.update(b, 0, n) } }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return@mapNotNull null
        bySize[file.length()]?.firstOrNull { it.sha256.equals(sha, ignoreCase = true) }?.let { Twin(file, it, location(space, it)) }
    }
}

fun Cloud.canRetry(id: String) = retries.containsKey(id)

/** Sends the failed uploads [ids] again, each in its own row. */
fun Cloud.retry(ids: Collection<String>) { again(ids.toSet(), CloudTransfer.State.Failed) }

// ---------------------------------------------------------------------------------------------------------------
// Pause (N-456): an upload stopped by hand keeps what it sent, for 7 days
// ---------------------------------------------------------------------------------------------------------------

/** An upload someone started: it can be paused. Downloads and moves can't, and a folder backup's files go with their folder ([CameraBackup.pause]). */
internal val CloudTransfer.pausable: Boolean get() = upload && moveTo.isEmpty() && !backup

/**
 * Pauses the uploads [ids]: their rows say so at once. The one that's going ends behind that and keeps the parts that are in
 * the channel, with its journal ([UploadJournals], for [UploadJournals.RETENTION_MS]); the waiting ones are passed over.
 */
fun Cloud.pause(ids: Collection<String>) {
    val mine = ids.toSet()
    val rows = transferState.value.filter { it.id in mine && it.going && it.pausable }.mapTo(HashSet()) { it.id }
    if (rows.isEmpty()) return
    rows.forEach(turns::remove)
    transferState.update { list -> list.map { if (it.id in rows && it.going) it.copy(state = CloudTransfer.State.Paused).stamped() else it } }
    rows.forEach(::cutOff)
    keepPaused(transferState.value.filter { it.id in rows && it.state == CloudTransfer.State.Paused })
    scope.launch { keepReading(rows); paused.save() }
    settle()
}

/** Ends the sending of row [id] now, as a pause does: what's in the channel stays there. */
internal fun Cloud.cutOff(id: String) { rowJobs[id]?.let { work -> pausedWork += work; work.cancel() } }

/** Lets the paused uploads [ids] go on from the parts that are in. False when the Safe has to be unlocked first. */
fun Cloud.goOn(ids: Collection<String>): Boolean = again(ids.toSet(), CloudTransfer.State.Paused)

/** Puts the rows [ids] that are [from] back in the queue. An account that's asleep is woken for it. False where the Safe is locked. */
private fun Cloud.again(ids: Set<String>, from: CloudTransfer.State): Boolean {
    val rows = transferState.value.filter { it.id in ids && it.state == from && retries.containsKey(it.id) }
    val (locked, open) = rows.partition { retries[it.id]?.space == CloudSpace.Safe && safeEngine == null }
    if (open.isEmpty()) return locked.isEmpty()
    // What has been sent still counts for one that was paused; one that failed finds out again.
    val now = open.associate { it.id to it.copy(state = CloudTransfer.State.Waiting, error = "", over = 0, done = if (from == CloudTransfer.State.Paused) it.done else 0) }
    transferState.update { list -> list.map { now[it.id] ?: it } }
    keepPaused(gone = now.keys)
    val items = open.mapNotNull { row -> retries[row.id]?.let { now.getValue(row.id) to it } }
    if (engine != null || items.all { it.second.space == CloudSpace.Safe }) sendAgain(items)
    else {
        val turn = Any()
        items.forEach { (row, _) -> turns[row.id] = turn }
        CloudService.start(context)
        scope.launch {
            resume()
            val awake = awaitReady(WAKE_MS)
            // Paused once more, or taken off the list, while it woke.
            val mine = items.filter { (row, _) -> turns[row.id] === turn }
            if (awake) sendAgain(mine)
            else mine.forEach { (row, _) -> turns.remove(row.id); set(row.id) { it.copy(state = CloudTransfer.State.Failed, error = msg("Qefto couldn't open this cloud. Open it, then try again.")) } }
        }
    }
    return locked.isEmpty()
}

private fun Cloud.sendAgain(items: List<Pair<CloudTransfer, Again>>) = items.groupBy { (_, again) -> again.space to again.parent }.forEach { (to, list) ->
    engineFor(to.first)?.let { engine -> send(engine, to.first, to.second, list) }
}

private const val WAKE_MS = 60_000L

/** Takes the uploads [ids] off the list for good, paused or failed: the parts they sent are deleted from the channel. */
fun Cloud.removeUploads(ids: Collection<String>) {
    val mine = ids.toSet()
    val rows = transferState.value.filter { it.id in mine && (it.state == CloudTransfer.State.Paused || it.state == CloudTransfer.State.Failed) }.mapTo(HashSet()) { it.id }
    transferState.update { list -> list.filterNot { it.id in rows } }
    letGo(rows)
}

/**
 * What's left of the uploads [ids], whose rows are gone: their place on the list of paused ones, copies made for them, and with
 * [parts] what they sent. Without, a failed one that was only cleared away keeps its journal, and the next start carries it on.
 */
internal fun Cloud.letGo(ids: Collection<String>, parts: Boolean = true) {
    keepPaused(gone = ids)
    val gone = ids.mapNotNull { id -> turns.remove(id); retries.remove(id) }
    // Beside the upload queue: another file may be going for hours, and a journal is this one's alone once it's claimed.
    if (gone.isNotEmpty()) scope.launch {
        for (again in gone) {
            if (parts) engineFor(again.space)?.let { abandon(it, again.space, again.parent, again.from) }
            runCatching { again.after(Again.End.Gone) }
            finished(again.from, again.grant)
        }
    }
}

/** The Safe was deleted or begun anew: its paused uploads go with it. [engine] is the Safe's until now, if it was open. */
internal fun Cloud.dropPausedSafe(engine: CloudEngine?) {
    val held = paused.all().filter { it.space == CloudSpace.Safe }
    transferState.update { list -> list.filterNot { it.safe && it.state == CloudTransfer.State.Paused } }
    if (held.isEmpty()) return
    held.forEach { retries.remove(it.row.id); turns.remove(it.row.id) }
    keepPaused(gone = held.map { it.row.id })
    scope.launch { for (k in held) { engine?.let { abandon(it, k.space, k.parent, k.from) }; finished(k.from, k.grant) } }
}

/** Deletes what an upload of [from] into [parent] left in the channel. One that is still ending is waited for. */
internal suspend fun Cloud.abandon(engine: CloudEngine, space: CloudSpace, parent: String, from: String) {
    val store = journals
    repeat(ENDS_TRIES) {
        val entry = runCatching { store.find(space.journalKey, from, parent) }.getOrNull()
        if (entry != null && store.claim(entry.transfer)) {
            try {
                if (engine.abandon(entry.state)) QeftoLog.i("cloud", "${entry.state.sent.size} part(s) of a removed upload were deleted from the channel")
                entry.file.delete()
            } catch (e: CancellationException) { throw e }
            // The journal stays, so they go when it's a week old.
            catch (e: Exception) { QeftoLog.w("cloud", "A removed upload's parts stay for now: ${e.javaClass.simpleName}") }
            finally { store.release(entry.transfer) }
            return
        }
        if (!store.busy(space.journalKey, from, parent)) return
        delay(ENDS_MS)
    }
}

private const val ENDS_TRIES = 100
private const val ENDS_MS = 200L

/** The notification's Pause: this account's uploads pause; what can't (downloads, moves) ends. The folders' backup has its own ([CameraBackup.pause]). */
fun Cloud.pauseTransfers() {
    val (ups, others) = transferState.value.filter { it.going && !it.backup }.partition { it.pausable }
    // The waiting ones first, so none of them begins as the one before it ends.
    others.sortedBy { it.state == CloudTransfer.State.Running }.forEach { stopOne(it.id) }
    pause(ups.map { it.id })
}

internal val Cloud.journalDir get() = place.files(context, "cloud-uploads").apply { mkdirs() }

/**
 * Where an upload keeps its place ([UploadResume]) after each part: a small file of QEFTO's ([UploadJournals], rc15:
 * versioned, with each sent part's hash). The file's own key is sealed with this phone's Keystore ([DeviceSecrets]);
 * without it (no Keystore) the place is kept without the key, so the parts can still be cleared away. [from] says
 * where the file is read from ("file:", "uri:", "backup:").
 */
internal val Cloud.journals get() = UploadJournals(journalDir, { secrets.seal(it) }, { secrets.open(it) })

internal val CloudSpace.journalKey get() = if (this == CloudSpace.Safe) "safe" else "cloud"

internal fun Cloud.journal(transfer: String, space: CloudSpace, from: String): UploadJournal = journals.journal(transfer, space.journalKey, from)

/**
 * rc15 (N-281): runs [block] with the journal for an upload of [from] into [parent]: the one of an earlier attempt at
 * the same file that can carry on (its state goes to the engine as the resume; the engine checks every part before it
 * skips it), or a new one named [transfer]. The journal is claimed while [block] runs, so nothing else carries it on
 * at the same time. An earlier journal whose file is already in the cloud is just removed.
 */
internal suspend fun <T> Cloud.withJournal(engine: CloudEngine, transfer: String, space: CloudSpace, from: String, parent: String,
    block: suspend (UploadJournal, UploadResume?) -> T): T {
    val store = journals
    var earlier = runCatching { store.find(space.journalKey, from, parent) }.getOrNull()?.takeIf { store.claim(it.transfer) }
    if (earlier != null && engine.index.get(earlier.state.id) != null) { earlier.file.delete(); store.release(earlier.transfer); earlier = null }
    val name = earlier?.transfer ?: transfer.also { store.claim(it) }
    if (earlier != null) QeftoLog.i("cloud", "Carrying on an earlier upload of this file after ${earlier.state.sent.size} part(s)")
    try {
        return block(store.journal(name, space.journalKey, from), earlier?.state)
    } finally { store.release(name) }
}

/**
 * beta96 (owner: "if the app is killed in background and the upload stops, reopening the app doesn't resume it …
 * make sure the chunks of broken uploaded files are deleted from telegram"): once the cloud is open, each upload
 * that was cut off carries on from its next part when its file can still be read (from the phone's storage, or a
 * file another app shared that QEFTO may still read); otherwise its parts are deleted from the channel. The Safe's
 * only when it's open.
 *
 * rc15 (N-281): what [UploadJournals.plan] says: backups are left for the next backup run, which carries them on;
 * journals not carried on for [UploadJournals.RETENTION_MS] and journals from before part hashes are abandoned
 * (their parts deleted, unless the file made it into the cloud); unreadable ones are removed; ones from a newer QEFTO
 * and ones in use are left alone.
 */
internal suspend fun Cloud.resumeUploads(only: CloudSpace? = null) {
    for (space in CloudSpace.entries) if (only == null || only == space) restorePaused(space)
    val store = journals
    for (step in store.plan()) when (step) {
        is UploadJournals.Step.Leave -> Unit
        is UploadJournals.Step.Remove -> { QeftoLog.w("cloud", "An upload journal was removed (${step.why})"); step.file.delete() }
        is UploadJournals.Step.Abandon -> {
            // The Safe's wait until it's open (its list says whether the file made it).
            val engine = engineFor(if (step.space == "safe") CloudSpace.Safe else CloudSpace.Cloud) ?: continue
            if (step.from != null && (listed(step.space, step.state?.parent, step.from) || BackupHolds.holds(context, step.from))) continue
            runCatching { if (step.state != null && engine.abandon(step.state)) QeftoLog.i("cloud", "An upload's ${step.state.sent.size} part(s) were deleted from the channel (${step.why})") }
            step.file.delete()
        }
        is UploadJournals.Step.LeaveForBackup -> {
            val engine = engine ?: continue
            if (engine.index.get(step.entry.state.id) != null) step.entry.file.delete()
        }
        is UploadJournals.Step.CarryOn -> {
            val entry = step.entry
            val state = entry.state
            val space = if (entry.space == "safe") CloudSpace.Safe else CloudSpace.Cloud
            if (only != null && only != space) continue
            val engine = engineFor(space) ?: continue
            val from = entry.from
            // Paused, or in the queue already: it's that row's ([restorePaused]; the Safe's paused ones wait for the Safe).
            if (listed(entry.space, state.parent, from)) continue
            if (engine.index.get(state.id) != null) { entry.file.delete(); dropSharedCopy(from); continue }
            if (!readable(from, state.size) || (state.encrypted && (state.key == null || state.prefix == null))) {
                runCatching { if (engine.abandon(state)) QeftoLog.i("cloud", "A cut-off upload's ${state.sent.size} part(s) were deleted from the channel") }
                entry.file.delete()
                dropSharedCopy(from)
                continue
            }
            QeftoLog.i("cloud", "Carrying on a cut-off upload after ${state.sent.size} part(s)")
            val row = CloudTransfer(entry.transfer, state.name, upload = true, total = state.size, done = state.sentBytes, batch = "carried-on", safe = space == CloudSpace.Safe)
            transferState.update { list -> list.filter { it.id != row.id } + row }
            send(engine, space, state.parent, listOf(row to Again(space, state.parent, from, state.name)))
        }
    }
}

/** Whether a row that's going or paused is the upload of [from] into [parent]: its journal is that row's. */
private fun Cloud.listed(space: String, parent: String?, from: String): Boolean {
    val to = if (space == CloudSpace.Safe.journalKey) CloudSpace.Safe else CloudSpace.Cloud
    if (parent != null && paused.find(to, parent, from) != null) return true
    val rows = retries.filterValues { it.space == to && it.parent == parent && it.from == from }.keys
    return rows.isNotEmpty() && transferState.value.any { it.id in rows && it.state != CloudTransfer.State.Failed }
}

/**
 * Stops every upload and download now (beta11): running ones are cancelled (the parts already sent are removed from
 * the channel), waiting ones are dropped, and a camera or folder backup in progress stops too.
 */
fun Cloud.stopTransfers() {
    // rc15 (N-281): the user stopped them: their parts already sent are deleted, not kept to carry on from.
    UploadStops.byUser()
    jobs.forEach { it.cancel() }; jobs.clear()
    CameraBackup.stop(context)
    // rc7 (owner: a stopped download or upload isn't a failure): the stopped rows go, instead of waiting under Failed.
    val stopped = transferState.value.filter { it.state == CloudTransfer.State.Waiting || it.state == CloudTransfer.State.Running }.map { it.id }.toSet()
    transferState.update { list -> list.filterNot { it.id in stopped } }
    stopped.forEach { retries.remove(it); turns.remove(it) }
    settle()
}

/**
 * rc26 (owner's 8.37 GB of Data): a file shared into QEFTO Cloud from another app is a copy in QEFTO's files; once its
 * upload is done, stopped or can't carry on, the copy goes ([from] is where the upload read it: "file:…").
 */
internal fun Cloud.dropSharedCopy(from: String) {
    val root = File(context.filesDir, dev.nostafobic.qefto.StorageTidy.SHARED)
    val file = File(from.removePrefix("file:")).takeIf { from.startsWith("file:") && it.path.startsWith(root.path + File.separator) } ?: return
    runCatching {
        file.delete()
        var dir = file.parentFile
        while (dir != null && dir != root && dir.listFiles().isNullOrEmpty()) { dir.delete(); dir = dir.parentFile }
    }
}

/** rc26: a row's own Stop ended its transfer. Not a cancellation: the batch it belongs to goes on with its next file. */
internal class RowStoppedException : Exception("You stopped it.")

/** N-456: an upload was paused ([pause]): its parts stay, and the files after it go on. Not a cancellation either. */
internal class RowPausedException : Exception("You paused it.")

/**
 * rc26 (owner: "there is no individual stop uploading button in the backup section"): Stop on one row of Backup. A
 * waiting row leaves the list and is skipped when its turn comes; a running upload or download is cancelled (an
 * upload's parts already sent are deleted, as with Stop all), and everything else carries on.
 */
fun Cloud.stopOne(id: String) {
    val row = transferState.value.firstOrNull { it.id == id } ?: return
    if (!row.going) return
    if (row.state == CloudTransfer.State.Waiting && row.pausable) {
        // Nothing of it runs, so nothing would end it; what it sent before a pause goes too (N-456).
        transferState.update { list -> list.filterNot { it.id == id } }
        turns.remove(id)
        cutOff(id)
        letGo(listOf(id))
        return settle()
    }
    stoppedRows += id
    rowJobs[id]?.cancel()
    if (!row.upload && row.moveTo.isEmpty()) synchronized(downloads) { downloads[row.node] }?.cancel()
    drop(id)
    settle()
}

/** rc26: true (and forgotten) when [row] was stopped by its own Stop before its turn came. */
internal fun Cloud.skipStopped(row: String) = stoppedRows.remove(row)

/** rc26: the user stopped this upload, by Stop all or by its own Stop (its parts already sent are then deleted). */
internal fun Cloud.stopsFor(row: String): () -> Boolean { val all = UploadStops.probe(); return { all() || row in stoppedRows } }

/**
 * rc26: runs [row]'s transfer so that its own Stop ([stopOne]) cancels it alone: it then throws [RowStoppedException].
 * Stop all, or the Safe locking, cancel it as before (a cancellation, which ends the whole batch).
 *
 * N-456: [pause] cancels it alone too, and it throws [RowPausedException]; [mine] says whether the row is still this job's to send.
 */
internal suspend fun <T> Cloud.stoppable(row: String, mine: () -> Boolean = { true }, block: suspend () -> T): T = coroutineScope {
    if (stoppedRows.remove(row)) throw RowStoppedException()
    val work = async { block() }
    rowJobs[row] = work
    // Paused between its turn and now.
    if (!mine()) { pausedWork += work; work.cancel() }
    try { work.await() }
    catch (e: CancellationException) {
        if (isActive && stoppedRows.remove(row)) throw RowStoppedException()
        if (isActive && work in pausedWork) throw RowPausedException()
        throw e
    } finally { rowJobs.remove(row, work); pausedWork -= work }
}

internal fun Cloud.drop(id: String) { transferState.update { list -> list.filterNot { it.id == id } }; retries.remove(id); turns.remove(id) }

fun Cloud.clearFinished() = clearFinished { true }

/** rc3: Backup → Done's or Failed's Clear: only the rows of [state] go (failed ones can't be retried after). */
fun Cloud.clearFinished(state: CloudTransfer.State) {
    if (state != CloudTransfer.State.Done && state != CloudTransfer.State.Failed) return
    clearFinished { it.state == state }
}

/** N-407: the same for the finished rows that [which] picks (a card's). A paused one isn't finished ([removeUploads]). */
fun Cloud.clearFinished(which: (CloudTransfer) -> Boolean) {
    val gone = transferState.value.filter { (it.state == CloudTransfer.State.Done || it.state == CloudTransfer.State.Failed) && which(it) }.mapTo(HashSet()) { it.id }
    transferState.update { list -> list.filter { it.id !in gone } }
    letGo(gone, parts = false)
}

/**
 * rc20: the folder backup notification's Stop: the file it was sending leaves Backup's list (a stop isn't a failure,
 * rc7), as Stop all's do. A row the stopped upload marks afterwards is already gone ([set] changes only rows there).
 */
internal fun Cloud.dropBackupRows() = dropRows { it.backup && it.going }

internal fun Cloud.dropRows(which: (CloudTransfer) -> Boolean) {
    transferState.update { list -> if (list.any(which)) list.filterNot(which) else list }
    settle()
}

/**
 * 374: how far row [id] is, told four times a second at most and once it's all there. Telegram tells every piece, and each
 * change goes through the whole list of transfers, which may be thousands long (a folder's upload), on every screen that
 * shows a mark for them.
 */
internal fun Cloud.progressOf(id: String): (Long, Long) -> Unit {
    var told = 0L
    return { done, total ->
        val now = android.os.SystemClock.elapsedRealtime()
        if (done >= total || now - told >= PROGRESS_MS || told == 0L) { told = now; set(id) { it.copy(done = done, total = total) } }
    }
}

private const val PROGRESS_MS = 250L

internal fun Cloud.set(id: String, change: (CloudTransfer) -> CloudTransfer) = transferState.update { list -> list.map { if (it.id == id) change(it).stamped() else it } }

/** With the time it was over, for its card (N-407). */
internal fun CloudTransfer.stamped() = if (over > 0 || going) this else copy(over = System.currentTimeMillis())

internal fun Cloud.settle() {
    if (transferState.value.none { it.state == CloudTransfer.State.Waiting || it.state == CloudTransfer.State.Running }) {
        // rc26: a quiet moment: Telegram's cache is trimmed if it's been six hours.
        trimTelegramCache()
    }
}

/** [node]'s preview if a list or grid has just shown it, else null; nothing is fetched or read for it. */
internal fun Cloud.keptThumbnail(node: CloudNode, space: CloudSpace = CloudSpace.Cloud): Bitmap? = (if (space == CloudSpace.Safe) safeThumbs else thumbs).get(node.id, 1)

/**
 * The decrypted preview of [node], big enough for [size], cached in memory (Safe previews are dropped when it locks)
 * unless it's needed once only ([keep] false: sorting the albums, which pushed the pictures on screen out).
 */
internal suspend fun Cloud.thumbnail(node: CloudNode, space: CloudSpace = CloudSpace.Cloud, size: PreviewSize = PreviewSize.Tile, keep: Boolean = true): Bitmap? {
    if (node.thumb == null) return null
    val cache = if (space == CloudSpace.Safe) safeThumbs else thumbs
    val px = size.px(context)
    // The Safe locked (or the account closed) while it was being decoded: it isn't kept.
    fun Bitmap.kept() = also { if (keep && engineFor(space) != null) cache.put(node.id, it, PictureMemory.serves(it, px)) }
    cache.get(node.id, px)?.let { return it }
    if (space == CloudSpace.Cloud) withContext(PictureMemory.decoding) { sharpPreview(node, px) }?.let { return it.kept() }
    val engine = engineFor(space) ?: return null
    // A few at a time: a folder of previews all at once made Telegram slow QEFTO down (FLOOD_WAIT on small downloads).
    val bytes = previewGate.withPermit { runCatching { engine.thumbnail(node) }.getOrNull() } ?: return null
    // N-365: off the main thread, which decoded every tile's picture itself as it scrolled in.
    return withContext(PictureMemory.decoding) { PictureMemory.decode(bytes, px) }?.kept()
}
