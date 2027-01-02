package dev.nostafobic.qefto.phonecopy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.compose.runtime.Immutable
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.nostafobic.qefto.LiveUpdate
import dev.nostafobic.qefto.QeftoActivity
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.RunningNotices
import dev.nostafobic.qefto.ShareDevice
import dev.nostafobic.qefto.ShareFile
import dev.nostafobic.qefto.Sharing
import dev.nostafobic.qefto.WorkNotice
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudNode
import dev.nostafobic.qefto.cloud.emergencyLock
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.files.PhoneFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** What goes into an emergency file (docs/v3/07-emergency-file.md › Making one), what people would miss most first. */
internal object EmergencyContent {
    internal var root: () -> File = { PhoneFiles.root }
    /** Whether Android lets Qefto read the phone's files. */
    internal var files: () -> Boolean = { PhoneFiles.granted }

    /** An emergency file this phone made on itself: what's in it is here anyway. Another phone's is a file like any other, and may be its only one. */
    fun own(f: File): Boolean = f.path in EmergencyBook.here

    /** A photo or a video, by its name; those in WhatsApp's folder belong to WhatsApp. */
    fun picture(path: String): Boolean = CloudNode.byName(path).let { it == CloudNode.Kind.Image || it == CloudNode.Kind.Video } && PhoneFacts.WHATSAPPS.none { path.startsWith("$it/") }

    /** The folder a file is counted with: the first one of its path, or the app's own in Android/media. "" for one that's in no folder. */
    fun folder(path: String): String = PhoneFacts.WHATSAPPS.firstOrNull { path.startsWith("$it/") } ?: path.split('/').let { p -> if (p.size < 2) "" else if (path.startsWith("Android/media/") && p.size > 3) p.take(3).joinToString("/") else p[0] }

    /** Contacts, calls, the list of apps, and the files of apps no store gives back. [phone]: the name this phone has in its copies. */
    suspend fun small(context: Context, phone: String): List<Source> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        fun packed(kind: String, count: Int, bytes: ByteArray) = Source(kind, kind, bytes.size.toLong(), now, count) { bytes.inputStream() }
        buildList {
            if (ContactsCopy.allowed(context)) ContactsCopy.people(context).let { if (it.isNotEmpty()) add(packed(EmergencyFile.CONTACTS, it.size, ContactsFile.pack(it))) }
            if (CallsCopy.allowed(context)) CallsCopy.calls(context).let { if (it.isNotEmpty()) add(packed(EmergencyFile.CALLS, it.size, CallsFile.pack(it))) }
            AppsCopy.listed(context).let { if (it.isNotEmpty()) add(packed(EmergencyFile.APPS, it.size, AppsFile.pack(it))) }
            addAll(apps(context, phone, stores = false))
        }
    }

    /** Photos and videos, the newest first, then the other files, then the apps a store gives back anyway. */
    suspend fun rest(context: Context, phone: String): List<Source> = withContext(Dispatchers.IO) {
        val top = root()
        val job = coroutineContext
        val (pictures, others) = if (!files()) emptyList<Source>() to emptyList() else top.walkTopDown().onEnter { d ->
            job.ensureActive()
            // What's in Android/data and obb is out of every app's reach; hidden folders hold what apps can make again.
            d == top || !d.name.startsWith('.') && !(d.parentFile?.name == "Android" && (d.name == "data" || d.name == "obb")) && !own(d)
        }.filter { it.isFile && !it.name.startsWith('.') && it.length() > 0 }.map { f -> Source(EmergencyFile.FILE, f.relativeTo(top).invariantSeparatorsPath, f.length(), f.lastModified()) { f.inputStream() } }.toList().partition { picture(it.name) }
        pictures.sortedByDescending { it.modified } + others.sortedBy { it.name } + apps(context, phone, stores = true)
    }

    private suspend fun apps(context: Context, phone: String, stores: Boolean): List<Source> {
        val out = SwitchBook.get(context).appsOut
        return AppsCopy.here(context).filter { (_, a) -> a.pkg !in out && a.pkg !in Stores.only && a.size in 1..AppFiles.LARGEST && a.returns == stores }.sortedBy { it.second.size }
            .mapNotNull { (app, a) -> runCatching { AppFiles.source(phone, app, a, app.installed) }.getOrNull()?.let { s -> Source(EmergencyFile.APP, s.name, s.size, s.modified, mark = s.source.orEmpty(), open = s.open) } }
    }

    /** How many of each kind are in [list], as the pages count them. */
    fun counts(list: EmergencyFile.Listing): Map<Piece, Int> = buildMap {
        fun of(kind: String) = list.items.firstOrNull { it.kind == kind }?.count ?: 0
        put(Piece.Contacts, of(EmergencyFile.CONTACTS)); put(Piece.Calls, of(EmergencyFile.CALLS)); put(Piece.Apps, of(EmergencyFile.APPS))
        val (pictures, others) = list.items.filter { it.kind == EmergencyFile.FILE }.partition { picture(it.name) }
        put(Piece.Photos, pictures.size); put(Piece.Folders, others.mapTo(HashSet()) { folder(it.name) }.size)
    }.filterValues { it > 0 }
}

/**
 * Makes an emergency file, one at a time. It goes on without the app ([EmergencyWork]); a stop, a restart or a drive that was
 * pulled out costs the piece that was being written, and nothing before it.
 */
internal object Emergency {
    /** How far it is. [counting]: looking at what goes in. [stopped]: it stands still, and [why] where it didn't stop by itself. */
    @Immutable
    data class Going(val counting: Boolean = true, val reading: Boolean = false, val done: Long = 0L, val of: Long = 0L, val stopped: Boolean = false, val why: EmergencyException.Why? = null)

    /** What was chosen on the page. [lock]: the account whose passphrase locks it, or null for [passphrase], a new one. */
    class Want(val everything: Boolean, val where: Where, val place: String, /** A folder's path or a picked place's address; empty for another device. */ val target: String, val lock: String?, val passphrase: CharArray = CharArray(0), val device: ShareDevice? = null)

    private val going = MutableStateFlow<Going?>(null)
    /** Null while nothing runs or waits. */
    val current: StateFlow<Going?> = going.asStateFlow()
    private val one = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Left free on the phone itself: Android slows down and stops apps without it. */
    private const val SPARE = 500L shl 20
    /** What a file made on this phone may take of it. */
    fun roomHere(at: File): Long = (room(at) - SPARE).coerceAtLeast(0)

    internal var content: suspend (Context, Making) -> List<Source> = { c, m -> phone(c, m.id).let { id -> EmergencyContent.small(c, id) + if (m.everything) EmergencyContent.rest(c, id) else emptyList() } }
    internal var work: (Context) -> Unit = { EmergencyWork.begin(it) }
    internal var lock: (Context, String, ByteArray) -> EmergencyFile.Lock? = { c, account, key -> Cloud.of(c, account).emergencyLock(key) }
    internal var shelf: (Context, Making) -> Shelf = { c, m -> when {
        m.where == Where.Device -> spared(ZipShelf(File(m.target), m.name))
        m.target.startsWith("content:") -> TreeShelf(c, Uri.parse(m.target), m.name)
        m.where == Where.Phone -> spared(FolderShelf(File(m.target, m.name)))
        else -> FolderShelf(File(m.target, m.name))
    } }
    private fun spared(s: Shelf) = object : Shelf by s { override fun free() = s.free().let { if (it < 0) it else (it - SPARE).coerceAtLeast(0) } }

    /** The name this phone has in its copies, or the file's own where Switch isn't set up. */
    internal fun phone(context: Context, id: String): String = SwitchBook.get(context).id.ifEmpty { id }

    /** Where a file for another device waits until it has arrived there. */
    private fun waiting(context: Context) = File(context.noBackupFilesDir, "emergency")

    /** "Qefto emergency 2026-12-30", or the next free name of that day. */
    internal fun name(at: Long, taken: Collection<String>): String {
        val plain = "${EmergencyFile.FOLDER} ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))}"
        return generateSequence(1) { it + 1 }.map { if (it == 1) plain else "$plain ($it)" }.first { it !in taken && "$it.zip" !in taken }
    }

    /** Begins one. The passphrase is wiped; what's kept of it is only the lock that's in the file anyway. */
    suspend fun begin(context: Context, want: Want, at: Long = System.currentTimeMillis()): Boolean = withContext(Dispatchers.IO) {
        val key = CloudCrypto.randomKey()
        try {
            val lock = if (want.lock != null) lock(context, want.lock, key) ?: return@withContext false else EmergencyFile.ownLock(want.passphrase, key)
            val taken = when { want.where == Where.Device -> emptyList(); want.target.startsWith("content:") -> runCatching { TreeShelf(context, Uri.parse(want.target), "").folders() }.getOrDefault(emptyList()); else -> File(want.target).list().orEmpty().toList() }
            val name = name(at, taken)
            if (want.where == Where.Device) waiting(context).deleteRecursively()
            val target = if (want.where == Where.Device) File(waiting(context), "$name.zip").path else want.target
            val leased = Lease.take(context, want.target, write = true)
            path(want, name)?.let { p -> EmergencyBook.update(context) { it.copy(here = it.here + p) } }
            EmergencyBook.update(context) { it.copy(making = Making(SwitchBook.newId(), at, want.where, want.place, target, name, want.everything, lock.text, EmergencyBook.seal(context, key), want.device?.id.orEmpty(), leased)) }
            going.value = Going()
            work(context)
            true
        } finally { key.fill(0); want.passphrase.fill(' ') }
    }

    /** Where it lies on this phone's own storage, or null anywhere else. */
    private fun path(want: Want, name: String): String? = if (want.where != Where.Phone) null else if (!want.target.startsWith("content:")) File(want.target, name).path
        else runCatching { android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(want.target)) }.getOrNull()?.takeIf { it.startsWith("primary:") }?.let { File(File(EmergencyContent.root(), it.removePrefix("primary:")), name).path }

    /** Goes on with the one that was begun. */
    fun goOn(context: Context) { if (EmergencyBook.get(context).making == null) return; going.value = Going(); work(context) }

    fun stop(context: Context) { EmergencyWork.stop(context); still() }

    /** One that was begun and isn't running, seen when its page opens. */
    fun look(context: Context) { if (EmergencyBook.get(context).making != null && going.value == null && !one.isLocked) going.value = Going(counting = false, stopped = true) }

    /** Gives it up: what was written of it goes, and nothing else in that place. */
    suspend fun giveUp(context: Context) = withContext(Dispatchers.IO) {
        EmergencyWork.stop(context)
        one.withLock {
            val m = EmergencyBook.get(context).making ?: return@withLock
            runCatching {
                if (m.where == Where.Device) waiting(context).deleteRecursively() else {
                    val shelf = shelf(context, m)
                    shelf.names().filter { it == EmergencyFile.README || it == EmergencyFile.LIST || it == EmergencyFile.COPY || Regex("qefto-[0-9]+\\.qefto").matches(it) }.forEach { runCatching { shelf.delete(it) } }
                    if (shelf is TreeShelf) shelf.deleteFolder() else File(m.target, m.name).delete()
                }
            }
            release(context, m)
            EmergencyBook.update(context) { s -> s.copy(making = null, here = s.here.filterTo(LinkedHashSet()) { File(it).exists() }) }
            going.value = null
        }
    }

    private fun release(context: Context, m: Making) { if (m.leased) Lease.giveBack(context, m.target, write = true) }

    /** It stands still where it is, so that the page goes on showing how far it got. */
    private fun still(why: EmergencyException.Why? = null) = going.update { (it ?: Going()).copy(counting = false, stopped = true, why = why) }

    internal fun readme(context: Context): String = context.resources.openRawResource(R.raw.emergency_readme).use { String(it.readBytes()) }

    /** This phone as the file names it, with the folders that are backed up, so a new phone can offer the same. */
    internal fun card(context: Context, m: Making): PhoneCard {
        val book = SwitchBook.get(context)
        val root = EmergencyContent.root().path
        return PhoneCard(phone(context, m.id), book.label.ifEmpty { SwitchBook.phoneLabel() }, Build.VERSION.SDK_INT, if (book.setUp) book.created else m.at, folders = CameraBackup.settings(context).folders.map { PhoneCopy.inside(it, root) }.sorted(), model = SwitchBook.phoneLabel())
    }

    /** What's left of it. True once nothing is left to do, also where it has to wait for the person. */
    internal suspend fun run(context: Context): Boolean = one.withLock {
        val m = EmergencyBook.get(context).making ?: run { going.value = null; return true }
        going.value = Going()
        try {
            withContext(Dispatchers.IO) {
                val key = EmergencyBook.open(context, m.key) ?: throw EmergencyException(EmergencyException.Why.Empty)
                val shelf = shelf(context, m)
                val before = if (shelf.once) null else before(shelf, m, key)
                val sources = content(context, m)
                val writer = EmergencyWriter(shelf, key, EmergencyFile.Lock(m.lock), card(context, m), m.everything, m.at, readme(context), m.id, before)
                QeftoLog.i("emergency", "Writing ${sources.size} things to ${m.where.key}${if (before != null) ", going on after ${before.pieces.size} pieces" else ""}")
                val list = writer.write(sources) { s -> going.value = Going(false, s.reading, s.done, s.of) }
                // As whoever gets it will read it: the .zip's own table is the one thing nobody has looked at yet.
                if (m.where == Where.Device) ZipReading(ChannelBytes(java.io.FileInputStream(m.target).channel)).let { zip -> try { EmergencyFile.find(zip) } finally { zip.close() } }
                made(context, m, list, writer.sha)
                key.fill(0)
            }
        } catch (e: CancellationException) { still(); throw e }
        catch (e: EmergencyException) { e.cause?.let { c -> QeftoLog.w("emergency", "The place said ${c.javaClass.simpleName}") }; failed(e.why) } catch (e: Exception) { QeftoLog.w("emergency", "It stopped: ${e.javaClass.simpleName}"); failed(EmergencyException.Why.Gone) }
        true
    }

    private fun failed(why: EmergencyException.Why) { QeftoLog.w("emergency", "It stopped: ${why.name}"); still(why) }

    /** The list of this same file from before the stop. */
    private fun before(shelf: Shelf, m: Making, key: ByteArray): EmergencyFile.Listing? = try { EmergencyFile.open(EmergencyFile.find(shelf), key).list.takeIf { it.id == m.id } } catch (e: EmergencyException) {
        // A drive that doesn't answer is never taken for an empty one, or what's on it would be written over.
        if (e.why == EmergencyException.Why.Gone && begun(shelf, m)) throw e
        null
    }
    private fun begun(shelf: Shelf, m: Making): Boolean = try { if (shelf is TreeShelf) m.name in shelf.folders() else File(m.target, m.name).exists() || !m.target.startsWith("content:") && !File(m.target).isDirectory } catch (_: java.io.IOException) { true }

    private fun made(context: Context, m: Making, list: EmergencyFile.Listing, sha: String) {
        val file = MadeFile(m.id, m.at, m.where, m.place, m.name, m.everything, list.bytes, list.pieces.size, EmergencyFile.Lock(m.lock).cloud, sha, list.missed, EmergencyContent.counts(list), arrived = m.where != Where.Device, phone = phone(context, m.id), lock = m.lock)
        EmergencyBook.update(context) { it.copy(making = null, last = file, notes = it.notes + file.copy(lock = "")) }
        going.value = null
        release(context, m)
        if (m.where == Where.Phone && !m.target.startsWith("content:")) runCatching { MediaScannerConnection.scanFile(context, File(m.target, m.name).listFiles().orEmpty().map { it.path }.toTypedArray(), null, null) }
        QeftoLog.i("emergency", "Made: ${list.items.size} things in ${list.pieces.size} pieces, ${list.bytes} bytes, ${list.missed} couldn't be read")
        scope.launch { EmergencyNotes.send(context) }
        if (m.where == Where.Device) send(context, m.device)
    }

    // ---- To another device ------------------------------------------------------------------------------------------------------

    /** The send in the hub that carries it, or null. */
    private val batch = MutableStateFlow<Long?>(null)
    val sending: StateFlow<Long?> = batch.asStateFlow()

    /** The .zip that waits to be sent, or null. */
    fun zip(context: Context): File? = EmergencyBook.get(context).last?.takeIf { it.where == Where.Device && !it.arrived }?.let { File(waiting(context), "${it.name}.zip") }?.takeIf { it.isFile }

    /** Sends the one that's ready to [device]; once it has arrived there, compared by the hub, the one here goes. False where that device isn't in the hub now. */
    fun send(context: Context, device: String): Boolean {
        val file = zip(context) ?: return false
        val to = Sharing.devices.value.firstOrNull { it.id == device } ?: return false
        val name = file.name
        val sent = Sharing.send(listOf(ShareFile(name, file.length(), "application/zip") { file }), listOf(to), title = name).firstOrNull() ?: return false
        batch.value = sent
        scope.launch {
            val rows = Sharing.outgoing.first { all -> all.filter { it.batch == sent }.none { it.phase.active } }.filter { it.batch == sent }
            if (rows.any { it.phase == Sharing.Phase.Done }) arrived(context, to.name)
            if (batch.value == sent) batch.value = null
        }
        return true
    }

    internal fun arrived(context: Context, place: String) { EmergencyBook.update(context) { s -> s.copy(last = s.last?.copy(arrived = true, place = place)) }; waiting(context).deleteRecursively() }

    /** The one that waits isn't wanted any more. */
    fun drop(context: Context) { waiting(context).deleteRecursively(); EmergencyBook.update(context) { s -> if (s.last?.arrived == false) s.copy(last = null, notes = s.notes.filter { it.id != s.last.id }) else s } }

    /** Whether [word] opens the last one. Only a try, on the lock it was made with; the letters are wiped. */
    fun opens(context: Context, word: CharArray): Boolean = try { EmergencyFile.Lock(EmergencyBook.get(context).last?.lock.orEmpty()).open(word).fill(0); true } catch (_: Exception) { false } finally { word.fill(' ') }

    internal fun setForTest(now: Going?) { going.value = now; batch.value = null }

    /** Why it stands still, in words to tell. */
    fun words(why: EmergencyException.Why?): String = when (why) {
        EmergencyException.Why.Gone -> GONE
        EmergencyException.Why.Full -> FULL
        EmergencyException.Why.Untrue -> UNTRUE
        EmergencyException.Why.Empty -> EMPTY
        else -> STOPPED
    }
    internal val GONE = msg("The drive isn't there. Plug it in again, and it goes on where it was.")
    private val FULL = msg("There's no room left in that place.")
    private val UNTRUE = msg("It gives back something else than what was written. Don't trust this drive; take another one.")
    private val EMPTY = msg("Nothing could be put in. Begin anew.")
    private val STOPPED = msg("It stands still. What's written stays.")
}

/** Writing an emergency file, which can take an hour: it goes on without the app, with a notification. It needs no internet. */
class EmergencyWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val kind = RunningNotices.Kind.Emergency

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (EmergencyBook.get(context).making == null) return Result.success()
        RunningNotices.begin(context, kind)
        val notice = WorkNotice(context, kind) { setForeground(it) }
        return try {
            runCatching { notice.show(notification(context, Emergency.current.value)) }
            coroutineScope {
                val follow = launch { RunningNotices.follow(kind, Emergency.current, { Emergency.current.value }) { notice.show(notification(context, it)) } }
                try { Emergency.run(context) } finally { withContext(NonCancellable) { follow.cancelAndJoin() } }
            }
            if (!shown) {
                val state = EmergencyBook.get(context)
                if (state.making == null && state.last != null) NightWatch.notify(context, tr("Your emergency file is ready"), if (state.last.where == Where.Phone) tr("Copy it to another device before you erase this phone.") else tr("Open Qefto to see what's next."))
                else Emergency.current.value?.why?.let { NightWatch.notify(context, tr("The emergency file isn't finished"), told(Emergency.words(it))) }
            }
            Result.success()
        } catch (e: CancellationException) { throw e } finally {
            if (isStopped && Build.VERSION.SDK_INT >= 31 && stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT) RunningNotices.pausedByAndroid(context, kind)
            RunningNotices.end(context, kind)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo { RunningNotices.expect(kind); return WorkNotice.info(kind, notification(applicationContext, Emergency.current.value)) }

    companion object {
        private const val WORK = "qefto-switch-emergency"
        private const val CHANNEL = "qefto_switch_emergency"
        /** Its page is on screen and says it itself. */
        @Volatile internal var shown = false

        fun begin(context: Context) {
            runCatching { WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<EmergencyWork>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()) }
        }
        fun stop(context: Context) { runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK) } }

        internal fun notification(context: Context, going: Emergency.Going?): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Emergency file"), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(context, 789, Intent(context, QeftoActivity::class.java).putExtra("switch", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val percent = going?.takeIf { !it.counting && it.of > 0 }?.let { (it.done * 100 / it.of).toInt().coerceIn(0, 100) }
            fun size(bytes: Long) = num(Formatter.formatShortFileSize(context, bytes))
            val builder = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_shield).setContentTitle(tr("Making your emergency file"))
                .setContentText(when { going == null || going.counting -> tr("Looking at what goes in"); going.stopped -> told(Emergency.words(going.why)); going.reading -> tr("Reading it back: {} of {}", size(going.done), size(going.of)); else -> tr("Writing: {} of {}", size(going.done), size(going.of)) })
                .setContentIntent(open).setCategory(Notification.CATEGORY_PROGRESS).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .setProgress(100, percent ?: 0, percent == null).setVisibility(Notification.VISIBILITY_PRIVATE)
            if (percent != null) LiveUpdate.promote(builder, tr("{}%", percent))
            return builder.build()
        }
    }
}
