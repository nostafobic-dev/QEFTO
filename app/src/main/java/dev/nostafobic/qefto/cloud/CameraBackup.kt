package dev.nostafobic.qefto.cloud

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.sync.withLock
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.RunningNotices
import dev.nostafobic.qefto.WorkNotice
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Automatic camera-roll backup to QEFTO Cloud (decision N-34). New photos and videos are uploaded into
 * "Camera roll / YYYY-MM" in the main cloud, encrypted unless the user chose otherwise. Each item is remembered by
 * its name, size and capture time (inside the encrypted log), so nothing is uploaded twice, even from another phone.
 */
object CameraBackup {
    enum class Scope(val label: String) { Camera("Camera only"), CameraAndScreenshots("Camera and screenshots"), Everything("All photos and videos") }

    data class Settings(
        val on: Boolean = false, val photos: Boolean = true, val videos: Boolean = true,
        val wifiOnly: Boolean = true, val charging: Boolean = false, val scope: Scope = Scope.Camera, val encrypt: Boolean = true,
        /** Folders on the phone backed up as they are, with their subfolders (N-41). Needs All files access. */
        val folders: List<String> = emptyList(),
        /** rc34 (N-308): the account each folder goes to (its path → account id); a folder not here goes to the first. */
        val accounts: Map<String, String> = emptyMap(),
    ) {
        val active get() = on || folders.isNotEmpty()

        /**
         * rc34: the account [path] is backed up to, among [ids] (the accounts on this phone): its own, or the first for
         * one turned on before rc34; null when its account was signed out of (the folder then waits, see [forgetAccount]).
         */
        fun accountOf(path: String, ids: List<String>): String? = accounts[path]?.let { id -> id.takeIf { it in ids } } ?: ids.firstOrNull().takeIf { path !in accounts }

        /** rc34: [path] backed up to [account] (a new folder goes to the account on screen). */
        fun withFolder(path: String, account: String) = copy(folders = (folders + path).distinct(), accounts = accounts + (path to account))

        fun withoutFolder(path: String) = copy(folders = folders - path, accounts = accounts - path)
    }

    data class Status(val lastRun: Long = 0, val uploaded: Int = 0, val waiting: Int = -1, val message: String = "", val running: Boolean = false)

    /**
     * rc20: where a pass is, for its notification: the file going now ([index] of [count], [size] bytes), the bytes of
     * the files before it in this pass ([before]) and of the whole pass ([bytes]).
     */
    data class Pass(val index: Int, val count: Int, val name: String, val size: Long, val before: Long, val bytes: Long)

    /** Counts a pass's files and bytes as they go (photos and videos first, then the backed-up folders' files). */
    internal class PassCounter(val count: Int, val bytes: Long, val report: (Pass) -> Unit) {
        private var index = 0
        private var before = 0L
        fun start(name: String, size: Long) = report(Pass(index, count, name, size.coerceAtLeast(0), before, bytes))
        fun done(size: Long) { index++; before += size.coerceAtLeast(0) }
    }

    /**
     * 2.1.0 (owner after rc13: "It should show all pending back up files too as a list, with a stop icon"): a file of
     * the pass going now that hasn't started yet ([key] as the pass knows it, [account] it goes to), listed on Backup →
     * Active under Waiting.
     */
    data class Queued(val key: String, val name: String, val size: Long, val account: String,
        /** N-407: its card, one for each folder of a pass, and the folder's name ([CloudTransfer.batch]). */
        val batch: String = "", val title: String = "")

    internal val queueState = MutableStateFlow<List<Queued>>(emptyList())
    /** The pass's files still to start, in their order ([Queued]); empty between passes. */
    val queue: StateFlow<List<Queued>> = queueState.asStateFlow()
    /** Files left out of the pass going now ([skip]); forgotten when it ends, so the next check backs them up. */
    private val skipped: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * 2.1.0 (owner after rc13): a waiting file's Stop on Backup: the pass going now passes it over and carries on with
     * the next one. Like a running file's Stop, it isn't forgotten: the next check (or Back up now) tries it again.
     */
    fun skip(key: String) = skip(setOf(key))

    /** Several at once: a folder's card stopped (N-407). */
    fun skip(keys: Set<String>) {
        if (keys.isEmpty()) return
        skipped += keys
        queueState.update { list -> list.filterNot { it.key in keys } }
    }

    /** [key]'s turn has come, and it's to be passed over: left out ([skip]), or its job is held. */
    internal fun passesOver(context: Context, key: String, job: String): Boolean = key in skipped || BackupHolds.isHeld(context, job)

    /** [key] is a row of the list from now on, or won't be one: it isn't waiting any more. */
    internal fun taken(key: String) = queueState.update { list -> if (list.firstOrNull()?.key == key) list.subList(1, list.size) else list.filterNot { it.key == key } }

    /** What's left of the folders' own files (not the apps'). */
    private val filesLeft: Int get() = queueState.value.count { !it.batch.startsWith("apps-") }

    // -- Pause (N-456) -------------------------------------------------------------------------------------------------

    /** Pause came while a pass was still looking: what it finds is held as soon as it's listed. */
    @Volatile private var holdListed = false

    /**
     * Pauses [jobs] of the backup ([BackupHolds.jobOf]; null: everything it has to send): nothing more of them goes up until they
     * go on ([goOn]). The file going now ends, and keeps the parts that are in. Backup itself stays on.
     */
    internal fun pause(context: Context, jobs: Collection<String>? = null) {
        val rows = Cloud.live().flatMap { c -> c.transfers.value.filter { it.backup }.map { c to it } }
        val queue = queueState.value
        val listed = (queue.map { it.batch } + rows.filter { it.second.going }.map { it.second.batch }).distinct()
            .mapNotNull { batch -> BackupHolds.jobOf(batch)?.let { it to batch } }.filter { (job, _) -> (jobs == null || job in jobs) && !BackupHolds.isHeld(context, job) }.toMap()
        if (jobs == null && passes.isLocked && listed.isEmpty()) holdListed = true
        if (listed.isEmpty()) return
        val now = System.currentTimeMillis()
        BackupHolds.hold(context, listed.map { (job, batch) ->
            val next = queue.filter { it.batch == batch }
            val mine = rows.filter { it.second.batch == batch }
            val sum = tally(mine.asSequence().map { it.second }, next, emptyMap())
            Held(job, next.firstOrNull()?.title ?: mine.first().second.title, next.firstOrNull()?.account ?: mine.first().first.accountId, batch, now,
                sum?.files ?: 0, sum?.got ?: 0, sum?.bytes ?: 0, sum?.done ?: 0)
        })
        rows.filter { (_, t) -> t.going && t.batch in listed.values }.forEach { (cloud, t) ->
            cloud.set(t.id) { if (it.going) it.copy(state = CloudTransfer.State.Paused) else it }
            cloud.cutOff(t.id)
        }
        QeftoLog.i("backup", "${listed.size} of the backup's jobs paused by hand")
    }

    /** Lets [jobs] of the backup go on from where they were (null: everything that's paused). */
    internal fun goOn(context: Context, jobs: Collection<String>? = null) {
        val noted = BackupHolds.load(context)
        val held = noted.values.filter { !it.released && (jobs == null || it.job in jobs) }.map { it.job }
        // Paused files whose note is gone: the next pass lists them anew.
        val lost = jobs.orEmpty().filterTo(HashSet()) { it !in noted }
        if (held.isEmpty() && lost.isEmpty()) return
        if (lost.isNotEmpty()) clearHeld(context, lost)
        BackupHolds.release(context, held)
        // After a pass that's going on without them, not instead of it.
        runNow(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    /** "Back up now": now means everything, what's paused too. */
    fun backUpNow(context: Context) {
        val held = BackupHolds.load(context).values.any { !it.released }
        BackupHolds.release(context, BackupHolds.load(context).keys)
        runNow(context, if (held) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP)
    }

    /** What was paused of [jobs] is listed again by a pass, or turned off: its old rows and places in the queue go. */
    private fun clearHeld(context: Context, jobs: Set<String>) {
        queueState.update { list -> if (list.any { BackupHolds.jobOf(it.batch) in jobs }) list.filterNot { BackupHolds.jobOf(it.batch) in jobs } else list }
        Cloud.live().forEach { c -> c.dropRows { it.backup && it.state == CloudTransfer.State.Paused && BackupHolds.jobOf(it.batch) in jobs } }
    }

    /** One photo or video on the phone. */
    data class Item(val uri: Uri, val key: String, val name: String, val size: Long, val mime: String, val taken: Long, val path: String, val video: Boolean)

    private val statusState = MutableStateFlow(Status())
    val status: StateFlow<Status> = statusState.asStateFlow()

    /** 2.0.1 part 2: where the pass going now is (null between passes), for the top bar's progress mark. */
    internal val passState = MutableStateFlow<Pass?>(null)
    val pass: StateFlow<Pass?> = passState.asStateFlow()

    const val FOLDER = "Camera roll"
    /** Where folder backups went before beta43; only looked for to move them out (see [flattenOldFolderBackups]). */
    const val FOLDERS = "Folder backups"
    private const val PERIODIC = "qefto-camera-periodic"
    private const val TRIGGER = "qefto-camera-trigger"
    private const val NOW = "qefto-camera-now"
    private const val TAG = "qefto-backup"

    private fun prefs(context: Context) = context.getSharedPreferences("qefto.camera", Context.MODE_PRIVATE)

    fun settings(context: Context): Settings = prefs(context).run {
        Settings(getBoolean("on", false), getBoolean("photos", true), getBoolean("videos", true), getBoolean("wifi", true),
            getBoolean("charging", false), runCatching { Scope.valueOf(getString("scope", null) ?: "") }.getOrDefault(Scope.Camera), getBoolean("encrypt", true),
            getStringSet("folders", emptySet()).orEmpty().sorted(),
            // rc34: "<account id>:<path>" (an id is a number, so the first ':' ends it).
            getStringSet("accounts", emptySet()).orEmpty().mapNotNull { e -> e.indexOf(':').takeIf { it > 0 }?.let { e.substring(it + 1) to e.substring(0, it) } }.toMap())
    }

    fun save(context: Context, settings: Settings) {
        prefs(context).edit().putBoolean("on", settings.on).putBoolean("photos", settings.photos).putBoolean("videos", settings.videos)
            .putBoolean("wifi", settings.wifiOnly).putBoolean("charging", settings.charging).putString("scope", settings.scope.name)
            .putBoolean("encrypt", settings.encrypt).putStringSet("folders", settings.folders.toSet())
            .putStringSet("accounts", settings.accounts.filterKeys { it in settings.folders }.map { (path, id) -> "$id:$path" }.toSet()).apply()
        // What isn't backed up any more can't be paused either.
        val off = BackupHolds.load(context).keys.filterTo(HashSet()) { it != BackupHolds.APPS && it !in settings.folders && !(it == BackupHolds.CAMERA && settings.on) }
        if (off.isNotEmpty()) { clearHeld(context, off); BackupHolds.forget(context, off) }
        schedule(context)
    }

    /**
     * rc34 (N-308): the folders backed up to account [id] stop: it's leaving this phone ([CloudAccounts.remove]), so
     * their files never start going to another account by themselves, or its phone backups were deleted. [ids] is the
     * accounts' list (before it goes).
     */
    fun forgetAccount(context: Context, id: String, ids: List<String>) {
        val now = settings(context)
        val gone = now.folders.filter { now.accountOf(it, ids) == id }
        if (gone.isEmpty()) return
        save(context, gone.fold(now) { s, path -> s.withoutFolder(path) })
        QeftoLog.i("backup", "${gone.size} backed-up folder(s) stopped with their account")
    }

    /**
     * beta25: folder backup replaces the camera-roll backup (owner: "it does the job anyway"). A camera-roll backup
     * that was on becomes a backup of the Camera folder, once; what's already in "Camera roll" stays there.
     */
    fun migrate(context: Context) {
        val p = prefs(context)
        if (p.getBoolean("migrated25", false)) return
        val now = settings(context)
        if (now.on) {
            val camera = File(dev.nostafobic.qefto.files.PhoneFiles.root, "DCIM/Camera").takeIf { it.isDirectory }?.path
            save(context, now.copy(on = false, folders = (now.folders + listOfNotNull(camera)).distinct()))
        }
        p.edit().putBoolean("migrated25", true).apply()
    }

    /** Folders worth suggesting, like Google Photos' device folders: the ones this phone has. */
    fun suggestions(): List<File> {
        val root = dev.nostafobic.qefto.files.PhoneFiles.root
        return listOf("DCIM/Camera", "Pictures/Screenshots", "DCIM/Screenshots", "Download", "Pictures", "Movies", "Documents", "Music",
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images", "Pictures/Telegram")
            .map { File(root, it) }.filter { it.isDirectory }
    }

    fun loadStatus(context: Context) {
        if (statusState.value.lastRun != 0L || statusState.value.running) return
        prefs(context).run { statusState.value = Status(getLong("lastRun", 0), getInt("uploaded", 0), getInt("waiting", -1), getString("message", "") ?: "") }
    }

    private fun report(context: Context, status: Status) {
        if (status.message != statusState.value.message || !status.running)
            dev.nostafobic.qefto.QeftoLog.i("backup", "${status.message} · uploaded ${status.uploaded} · waiting ${status.waiting}")
        statusState.value = status
        if (!status.running) prefs(context).edit().putLong("lastRun", status.lastRun).putInt("uploaded", status.uploaded)
            .putInt("waiting", status.waiting).putString("message", status.message).apply()
    }

    private fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Full access to photos and videos. */
    fun fullAccess(context: Context) = if (Build.VERSION.SDK_INT >= 33)
        granted(context, Manifest.permission.READ_MEDIA_IMAGES) || granted(context, Manifest.permission.READ_MEDIA_VIDEO)
    else granted(context, Manifest.permission.READ_EXTERNAL_STORAGE)

    /** Android 14+: the user allowed only some photos. */
    fun partialAccess(context: Context) = Build.VERSION.SDK_INT >= 34 && !fullAccess(context) && granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    fun hasAccess(context: Context) = fullAccess(context) || partialAccess(context)

    private fun constraints(settings: Settings) = Constraints.Builder()
        .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(settings.charging)
        .setRequiresBatteryNotLow(true)

    /**
     * How often the automatic check runs when no new file woke it. rc13 (owner: "isn't automatically backing up
     * folders while the option is already on"): every hour, was six, so a file the wake-up missed waits an hour at most.
     */
    internal const val EVERY_HOURS = 1L

    private fun periodic(settings: Settings, delayHours: Long = 0) =
        PeriodicWorkRequestBuilder<CameraBackupWorker>(EVERY_HOURS, TimeUnit.HOURS).setConstraints(constraints(settings).build())
            .setInitialDelay(delayHours, TimeUnit.HOURS).addTag(TAG).build()

    /** 3.0.0: whether the shared check has anything to do: folders to back up, or Switch's own copies ([dev.nostafobic.qefto.phonecopy.PhoneCopy]). */
    internal fun wanted(context: Context, settings: Settings = settings(context)) = settings.active || dev.nostafobic.qefto.phonecopy.PhoneCopy.active(context)

    /** A check every [EVERY_HOURS], plus a wake-up whenever new photos, videos or files appear. */
    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        val settings = settings(context)
        dev.nostafobic.qefto.phonecopy.NightWatch.ensure(context)
        if (!wanted(context, settings)) { stop(context); return }
        work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic(settings))
        armTrigger(context, settings)
    }

    /**
     * rc13: makes sure the automatic check and the wake-up are there while backup is on, whatever dropped them (before
     * rc13, "Stop all" on the cloud notice cancelled both and only changing a setting brought them back). Called when
     * QEFTO starts. A pass that is running (it may be what started QEFTO) isn't cut off: the wake-up is kept as it is
     * ([ExistingWorkPolicy.KEEP]) and the check is only updated ([ExistingPeriodicWorkPolicy.UPDATE], which also moves a
     * phone's six-hour check to [EVERY_HOURS]).
     */
    fun ensureScheduled(context: Context) {
        val settings = settings(context)
        if (!wanted(context, settings)) return
        dev.nostafobic.qefto.phonecopy.NightWatch.ensure(context)
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic(settings))
        work.enqueueUniqueWork(TRIGGER, ExistingWorkPolicy.KEEP, triggerRequest(settings))
    }

    private fun armTrigger(context: Context, settings: Settings) {
        WorkManager.getInstance(context).enqueueUniqueWork(TRIGGER, ExistingWorkPolicy.REPLACE, triggerRequest(settings))
    }

    private fun triggerRequest(settings: Settings): androidx.work.OneTimeWorkRequest {
        val trigger = constraints(settings)
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            // New files of any kind in a backed-up folder wake it too (beta25).
            .addContentUriTrigger(MediaStore.Files.getContentUri("external"), true)
            .setTriggerContentUpdateDelay(30, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(10, TimeUnit.MINUTES)
            .build()
        return OneTimeWorkRequestBuilder<CameraBackupWorker>().setConstraints(trigger).addTag(TAG).build()
    }

    /**
     * Stops backing up now, including a pass that is uploading this moment (beta11: turning backup off really stops it).
     * rc13: stopping every job also cancelled the automatic check and the wake-up while backup stayed on ("Stop all" on
     * the cloud notice), so nothing went up by itself again until a setting changed. While backup is on they're set up
     * again: the wake-up waits for the next new file, the check starts its count again ([EVERY_HOURS] from now), so the
     * pass just stopped doesn't start again at once.
     */
    fun stop(context: Context) {
        // rc15 (N-281): only the user stops backups this way (Stop all, backup turned off): the parts of a backup going
        // now are deleted, not kept to carry on from (a stop by Android keeps them).
        UploadStops.byUser()
        val work = WorkManager.getInstance(context)
        val settings = settings(context)
        if (!wanted(context, settings)) { work.cancelUniqueWork(PERIODIC); work.cancelUniqueWork(TRIGGER) }
        work.cancelUniqueWork(NOW)
        work.cancelAllWorkByTag(TAG)
        if (wanted(context, settings)) {
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, periodic(settings, delayHours = EVERY_HOURS))
            armTrigger(context, settings)
        }
        if (statusState.value.running) report(context, statusState.value.copy(running = false, message = msg("Stopped.")))
    }

    /**
     * Backs up now (still honouring Wi-Fi only and charging). beta56 (owner's beta log): Android runs a job ahead of
     * others ("expedited") only with network and storage conditions; with "Only while charging" on it refused the job
     * and QEFTO closed when a folder was added. Then it runs as ordinary work, which waits for the charger anyway.
     */
    fun runNow(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val settings = settings(context)
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(NOW, policy, nowRequest(settings)) }
            .recoverCatching { if (policy == ExistingWorkPolicy.KEEP) throw it; WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, nowRequest(settings)) }
            .onFailure { dev.nostafobic.qefto.QeftoLog.w("backup", "Backing up now couldn't be scheduled: ${it.javaClass.simpleName}") }
        statusState.value = statusState.value.copy(message = if (settings.wifiOnly) msg("Starting when Wi-Fi is available…") else msg("Starting…"))
    }

    /**
     * The "back up now" job for [settings], ahead of other work. beta96 (owner: "while the toggle 'only while charging'
     * is on, the backup now button doesn't backup files immediately"): asking for it now means now, so it doesn't wait
     * for the charger (the automatic runs still do); Wi-Fi only still holds.
     */
    internal fun nowRequest(settings: Settings): androidx.work.OneTimeWorkRequest {
        val request = OneTimeWorkRequestBuilder<CameraBackupWorker>()
            .setConstraints(constraints(settings).setRequiresCharging(false).setRequiresBatteryNotLow(false).build())
            .addTag(TAG)
        request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        return request.build()
    }

    /**
     * 2.0.1 (owner: with two accounts, a folder backed up to the account not on screen waited until QEFTO was opened):
     * the accounts that folder backup (or the camera roll's) sends to. They stay awake like the one on screen
     * ([CloudAccounts.shouldSleep]) and open when QEFTO starts ([CloudAccounts.resumeAll]).
     */
    fun accountsBackingUp(context: Context): Set<String> {
        val settings = settings(context)
        val switch = dev.nostafobic.qefto.phonecopy.PhoneCopy.accounts(context)
        if (!settings.active) return switch
        val ids = CloudAccounts.all(context)
        return switch + (settings.folders.mapNotNull { settings.accountOf(it, ids) } + listOfNotNull(CloudAccounts.backupAccount(context).takeIf { settings.on })).toSet()
    }

    /**
     * 2.0.1: a pass that found an account still waking (not signed out, not locked: still connecting) checks again in
     * [RETRY_MINUTES] instead of waiting for the hourly check; at most [MAX_RETRIES] times in a row.
     */
    private fun retrySoon(context: Context) {
        val prefs = prefs(context)
        val tries = prefs.getInt("retries", 0)
        if (tries >= MAX_RETRIES) { QeftoLog.w("backup", "An account still wasn't ready after $tries tries; the hourly check carries on"); return }
        prefs.edit().putInt("retries", tries + 1).apply()
        val request = OneTimeWorkRequestBuilder<CameraBackupWorker>().setConstraints(constraints(settings(context)).build())
            .setInitialDelay(RETRY_MINUTES, TimeUnit.MINUTES).addTag(TAG).build()
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(RETRY, ExistingWorkPolicy.REPLACE, request) }
    }

    internal const val RETRY_MINUTES = 2L
    internal const val MAX_RETRIES = 5
    private const val RETRY = "qefto-camera-retry"

    /** The stable key an item is remembered by. */
    fun key(name: String, size: Long, taken: Long) = "cam:$name:$size:$taken"

    /** Which items [scope] covers, by their folder on the phone. */
    fun inScope(path: String, scope: Scope): Boolean {
        val p = path.lowercase()
        return when (scope) {
            Scope.Camera -> p.startsWith("dcim/")
            Scope.CameraAndScreenshots -> p.startsWith("dcim/") || "screenshot" in p
            Scope.Everything -> true
        }
    }

    /** Photos and videos on the phone that [settings] covers, newest first. */
    fun scan(context: Context, settings: Settings): List<Item> {
        val out = ArrayList<Item>()
        fun query(collection: Uri, video: Boolean) {
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.RELATIVE_PATH)
            runCatching {
                context.contentResolver.query(collection, columns, "${MediaStore.MediaColumns.IS_PENDING} = 0", null,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        val size = c.getLong(2)
                        if (size <= 0) continue
                        val taken = if (c.isNull(3)) c.getLong(4) * 1000 else c.getLong(3)
                        val path = c.getString(6).orEmpty()
                        if (!inScope(path, settings.scope)) continue
                        out += Item(ContentUris.withAppendedId(collection, c.getLong(0)), key(name, size, taken), name, size,
                            c.getString(5) ?: if (video) "video/mp4" else "image/jpeg", taken, path, video)
                    }
                }
            }
        }
        if (settings.photos) query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false)
        if (settings.videos) query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
        return out.sortedByDescending { it.taken }
    }

    fun month(taken: Long): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date(taken))

    /** Items already in the cloud: what "Free up space" may remove from the phone. */
    fun backedUp(context: Context, engine: CloudEngine): List<Uri> {
        val done = engine.index.sources()
        return scan(context, settings(context).copy(photos = true, videos = true, scope = Scope.Everything)).filter { it.key in done }.map { it.uri }
    }

    private suspend fun folder(engine: CloudEngine, parent: String, name: String, encrypted: Boolean): String =
        engine.index.children(parent).let { c -> c.firstOrNull { it.folder && it.name == name } ?: c.firstOrNull { it.folder && it.name.equals(name, ignoreCase = true) } }?.id
            ?: engine.makeFolder(parent, name, encrypted).id

    /** One backup pass. Returns how many items were uploaded. [stopped] is checked between items. */
    suspend fun run(context: Context, stopped: () -> Boolean, progress: (Pass) -> Unit = {}): Int =
        // 2.0.1: passes take turns (the hourly check, a new file's wake-up, Back up now and a retry could overlap and
        // send the same file twice); the next one looks again once the last is done.
        passes.withLock {
            try {
                // 3.0.0: Switch's own copies go first: they're small, and the ones people would miss most.
                val own = dev.nostafobic.qefto.phonecopy.PhoneCopy.pass(context, stopped)
                // What the cloud has to know of an emergency file made without the internet.
                if (!stopped()) dev.nostafobic.qefto.phonecopy.EmergencyNotes.send(context)
                // Everything there is to send is listed first, in its order, so its size is known from the start: the apps nobody
                // else has, the folders' files, and the apps a store gives back.
                BackupHolds.releaseOld(context)
                val apps = dev.nostafobic.qefto.phonecopy.AppFiles
                val here = if (own == null || own.waiting != null || stopped()) null else apps.look(context)
                val looked = if (stopped()) null else lookFor(context)
                list(context, here?.let { apps.queued(it, stores = false) }.orEmpty() + looked?.queued.orEmpty() + here?.let { apps.queued(it, stores = true) }.orEmpty())
                val own1 = if (here == null || stopped()) 0 else apps.pass(context, here, stores = false, stopped, progress).saved
                val photos = if (looked == null) 0 else runPass(context, looked, stopped, progress)
                val own2 = if (here == null || stopped()) 0 else apps.pass(context, here, stores = true, stopped, progress).saved
                dev.nostafobic.qefto.phonecopy.PhoneCopy.passed(context, own, photos, own1 + own2)
                if (own != null && own.waiting == null && !stopped()) try { dev.nostafobic.qefto.phonecopy.NightWatch.daily(context) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { QeftoLog.w("switch", "The daily look stopped: ${e.javaClass.simpleName}") }
                photos
            } finally {
                // What's paused stays listed, in its card.
                queueState.update { list -> list.filter { q -> BackupHolds.jobOf(q.batch)?.let { BackupHolds.isHeld(context, it) } == true } }
                skipped.clear(); holdListed = false
            }
        }

    /** A pass's files, in place of what an earlier one left. A job that was paused goes on in the card it had. */
    private fun list(context: Context, queued: List<Queued>) {
        val jobs = queued.mapNotNullTo(HashSet()) { BackupHolds.jobOf(it.batch) }
        // Paused ones keep their list; what goes on, or went up in some other way meanwhile, is listed anew.
        val held = BackupHolds.load(context)
        val paused = held.values.filter { !it.released }.mapTo(HashSet()) { it.job }
        val before = queueState.value
        clearHeld(context, held.keys.filterTo(HashSet()) { it !in paused })
        queueState.value = before.filter { BackupHolds.jobOf(it.batch) in paused } + queued.filter { BackupHolds.jobOf(it.batch) !in paused }
        BackupHolds.forget(context, held.keys - paused)
        if (holdListed) { holdListed = false; pause(context) }
        if (jobs.isNotEmpty()) QeftoLog.i("backup", "${queued.size} file(s) to send in ${jobs.size} job(s), ${paused.size} paused")
    }

    private val passes = kotlinx.coroutines.sync.Mutex()

    /** What a pass found to send from the camera roll ([pending], into [first]) and the folders. */
    private class Looked(val settings: Settings, val first: String, val pending: List<Item>, val folderFiles: List<FolderFile>, val indexes: List<Pair<Cloud, CloudIndex>>,
        val waitingNote: String?, val queued: List<Queued>)

    /** Looks what's new on the phone; null when there's nothing to look for, or nowhere to send it. */
    private suspend fun lookFor(context: Context): Looked? {
        val settings = settings(context)
        if (!settings.active) return null
        if (settings.on && !hasAccess(context)) { report(context, Status(System.currentTimeMillis(), 0, -1, msg("Qefto needs access to your photos and videos."))); return null }
        // rc34 (N-308): each folder goes to its own account (the camera roll, from before beta25, to the first); the
        // accounts with something to back up wake together.
        val ids = CloudAccounts.all(context)
        val first = CloudAccounts.backupAccount(context)
        // N-456: what's paused isn't looked through either.
        val roll = settings.on && !BackupHolds.isHeld(context, BackupHolds.CAMERA)
        val folderAccounts = settings.folders.filter { !BackupHolds.isHeld(context, it) }.mapNotNull { path -> settings.accountOf(path, ids)?.let { it to path } }.groupBy({ it.first }, { it.second })
        val targets = (listOfNotNull(first.takeIf { roll }) + folderAccounts.keys).distinct()
        if (targets.isEmpty()) return null
        val shown = CloudAccounts.shownId(context)
        val ready = kotlinx.coroutines.coroutineScope {
            targets.map { id -> async {
                val cloud = Cloud.of(context, id)
                // 2.0.1: which account a pass waits for, and how long, so a log can tell why a backup didn't start.
                val woke = android.os.SystemClock.elapsedRealtime()
                val asleep = cloud.phase.value !is CloudPhase.Ready
                cloud.resume()
                val ok = cloud.awaitReady(90_000)
                val took = (android.os.SystemClock.elapsedRealtime() - woke) / 1000
                if (!ok) QeftoLog.w("backup", "account $id${if (id == shown) " (on screen)" else ""} not ready after $took s: ${cloud.phase.value.javaClass.simpleName}")
                else if (asleep) QeftoLog.i("backup", "account $id${if (id == shown) " (on screen)" else ""} ready for its backup in $took s")
                id.takeIf { ok }
            } }.awaitAll().filterNotNull()
        }
        // 2.0.1: an account that is still connecting (not one that needs the user) is tried again in a few minutes.
        val stillWaking = targets.filter { it !in ready }.any { id ->
            val phase = Cloud.of(context, id).phase.value
            phase !is CloudPhase.Off && phase !is CloudPhase.SignedOut && phase !is CloudPhase.Unlock && phase !is CloudPhase.Phone
        }
        if (stillWaking) retrySoon(context) else prefs(context).edit().putInt("retries", 0).apply()
        val waiting = targets.filter { it !in ready }.map { Cloud.of(context, it).named }
        val waitingNote = if (waiting.isEmpty()) null else if (waiting.size == 1) msg("Waiting for {} to be signed in and unlocked.", waiting[0])
            else msg("Waiting for {} and {} to be signed in and unlocked.", waiting.dropLast(1).joinToString(", "), waiting.last())
        if (ready.isEmpty()) { report(context, statusState.value.copy(message = if (ids.size > 1) waitingNote!! else msg("Waiting for Qefto Cloud to be signed in and unlocked."), running = false)); return null }
        for (id in ready) {
            val engine = Cloud.of(context, id).engine ?: continue
            runCatching { engine.sync() }
            if (folderAccounts[id] != null) runCatching { flattenOldFolderBackups(engine) }
        }
        // Backed up by QEFTO, or skipped because the same content was already there (beta18), in any account on this
        // phone (rc34, "treated as one": a file goes up once, to one account).
        val everyone = ids.map { Cloud.of(context, it) }
        val done = backedUpAnywhere(everyone)
        val indexes = knownIndexes(everyone)
        val pending = if (roll && first in ready) scan(context, settings).filter { it.key !in done } else emptyList()
        val folderFiles = if (folderAccounts.isNotEmpty() && dev.nostafobic.qefto.files.PhoneFiles.granted)
            ready.flatMap { id -> folderAccounts[id].orEmpty().map(::File).filter { it.isDirectory }.flatMap { folder -> walk(folder).map { FolderFile(id, folder, it) } } }
                .filter { folderKey(it.folder, it.file) !in done }
        else emptyList()
        // 2.1.0 (owner after rc13): every file of the pass, listed on Backup until its turn comes. One that was paused goes on in its card.
        val started = System.currentTimeMillis()
        val camera = BackupHolds.batchOf(context, BackupHolds.CAMERA) ?: "backup-$started"
        val batches = HashMap<String, String>()
        val queued = pending.map { Queued(it.key, it.name, it.size.coerceAtLeast(0), first, camera, FOLDER) } + folderFiles.map { f ->
            val path = f.folder.path
            Queued(folderKey(f.folder, f.file), f.file.name, f.file.length(), f.account, batches.getOrPut(path) { BackupHolds.batchOf(context, path) ?: "backup-$started-$path" }, f.folder.name)
        }
        return Looked(settings, first, pending, folderFiles, indexes, waitingNote, queued)
    }

    private suspend fun runPass(context: Context, found: Looked, stopped: () -> Boolean, progress: (Pass) -> Unit): Int {
        val (pending, folderFiles) = found.pending to found.folderFiles
        val settings = found.settings
        val waitingNote = found.waitingNote
        val pass = PassCounter(found.queued.size, found.queued.sumOf { it.size }, progress)
        if (pending.isEmpty() && folderFiles.isNotEmpty()) return runFolders(context, settings, folderFiles, found.indexes, stopped, pass, waitingNote, found.queued)
        report(context, Status(System.currentTimeMillis(), 0, pending.size, if (pending.isEmpty()) waitingNote ?: msg("Everything is backed up.") else msg("Backing up…"), running = pending.isNotEmpty()))
        if (pending.isEmpty()) return 0
        val cloud = Cloud.of(context, found.first)
        val engine = cloud.engine ?: return 0
        val others = found.indexes.filter { it.first !== cloud }
        val root = folder(engine, CloudIndex.ROOT, FOLDER, settings.encrypt)
        var uploaded = 0
        var failed = 0
        for ((i, item) in pending.withIndex()) {
            if (stopped() || !settings(context).on) break
            if (passesOver(context, item.key, BackupHolds.CAMERA)) { pass.done(item.size); continue }
            pass.start(item.name, item.size)
            val month = folder(engine, root, month(item.taken), settings.encrypt)
            val source = cloud.source(item.uri, item.name, item.key, item.taken)
            var stoppedOne = false
            if (cloud.uploadSources(listOf(source), month, stopped = { stoppedOne = true }, elsewhere = others,
                    batch = found.queued[i].batch, title = found.queued[i].title, listed = { taken(item.key) }) == 1) uploaded++ else if (!stoppedOne) failed++
            pass.done(item.size)
            report(context, Status(System.currentTimeMillis(), uploaded, filesLeft, msg("Backing up…"), running = true))
        }
        if (folderFiles.isNotEmpty() && !stopped()) uploaded += runFolders(context, settings, folderFiles, found.indexes, stopped, pass, waitingNote, found.queued.drop(pending.size))
        // The last few photos' previews go out together now, not after the quiet wait (beta14).
        cloud.sendPreviews()
        val left = (pending.size + folderFiles.size - uploaded).coerceAtLeast(0)
        report(context, Status(System.currentTimeMillis(), uploaded, left, when {
            left == 0 -> waitingNote ?: msg("Everything is backed up.")
            failed > 0 -> msg("{} couldn't be uploaded. Qefto tries again later.", failed)
            else -> cutShort(context)
        }))
        return uploaded
    }

    /** Why a pass ended with files left. */
    private fun cutShort(context: Context): String = if (BackupHolds.load(context).values.any { !it.released }) PAUSED else msg("Paused. Qefto continues when the conditions allow.")

    /** You paused it, here or in the notification. */
    internal val PAUSED = msg("Paused. What was sent stays for 7 days.")

    /** rc34: a file of a backed-up [folder] and the account it goes to. */
    internal data class FolderFile(val account: String, val folder: File, val file: File)

    /**
     * beta43 (owner): backed-up folders go straight to the top of the cloud, not under "Folder backups". Folders backed
     * up before are moved out once: where the top already has a folder of that name, their contents join it, and a
     * file whose name is already taken there stays where it was, so nothing is replaced or lost. Files already backed
     * up aren't sent again (they're known by their phone path, not their place in the cloud).
     */
    internal suspend fun flattenOldFolderBackups(engine: CloudEngine) {
        val old = engine.index.children(CloudIndex.ROOT).firstOrNull { it.folder && it.name == FOLDERS } ?: return
        suspend fun merge(from: String, into: String) {
            for (child in engine.index.children(from)) {
                val same = engine.index.children(into).firstOrNull { it.name == child.name }
                when {
                    same == null -> engine.move(child.id, into)
                    same.folder && child.folder -> {
                        merge(child.id, same.id)
                        if (engine.index.children(child.id).isEmpty()) engine.delete(child.id)
                    }
                    else -> Unit // that name is taken by a file there: this one stays where it was
                }
            }
        }
        merge(old.id, CloudIndex.ROOT)
        if (engine.index.children(old.id).isEmpty()) engine.delete(old.id)
    }

    /**
     * Uploads files from the backed-up folders into "<folder> / …" at the top of each folder's account's cloud, keeping
     * their subfolders (beta43). A file whose content another account already has is skipped there (rc34).
     */
    private suspend fun runFolders(context: Context, settings: Settings, files: List<FolderFile>, indexes: List<Pair<Cloud, CloudIndex>>,
        stopped: () -> Boolean, pass: PassCounter, waitingNote: String?, queued: List<Queued>): Int {
        var uploaded = 0
        val used = LinkedHashSet<Cloud>()
        for ((i, item) in files.withIndex()) {
            if (stopped()) break
            val (account, folder, file) = item
            val size = file.length()
            val key = queued[i].key
            if (passesOver(context, key, folder.path)) { pass.done(size); continue }
            // Turned off, or sent to another account, since the pass began.
            val now = settings(context)
            if (folder.path !in now.folders || now.accountOf(folder.path, CloudAccounts.all(context)) != account) { taken(key); pass.done(size); continue }
            pass.start(file.name, size)
            val cloud = Cloud.of(context, account)
            used += cloud
            val parents = listOf(folder.name) + (file.parentFile?.relativeTo(folder)?.invariantSeparatorsPath?.split('/').orEmpty())
            val parent = runCatching { cloud.ensureFolder(parents, settings.encrypt) }.getOrNull()
            if (parent == null) { taken(key); pass.done(size); continue }
            if (cloud.uploadSources(listOf(cloud.fileSource(file, folderKey(folder, file))), parent, elsewhere = indexes.filter { it.first !== cloud },
                    batch = queued[i].batch, title = queued[i].title, listed = { taken(key) }) == 1) uploaded++
            pass.done(size)
            report(context, Status(System.currentTimeMillis(), uploaded, filesLeft, msg("Backing up folders…"), running = true))
        }
        used.forEach { it.sendPreviews() }
        if (files.isNotEmpty()) report(context, Status(System.currentTimeMillis(), uploaded, (files.size - uploaded).coerceAtLeast(0),
            if (uploaded == files.size) waitingNote ?: msg("Everything is backed up.") else cutShort(context)))
        return uploaded
    }

    /**
     * rc20 (owner: "it doesn't show a live progress bar for folder backup"): the running pass's notification, read like
     * the other transfers' (rc4): "Backing up 3 of 40 files", the file going now and "1.2 GB / 3.4 GB" of the whole
     * pass, the speed and time left by the app's name, the pass's bar, and Pause (N-456: this pass; backup stays on, and
     * what's paused goes on by hand or after a week). A Live Update on Android 16 while files go up; nothing private on the lock screen.
     */
    internal fun notification(context: Context, notice: BackupNotice): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("qefto_camera", tr("Folder backup"), NotificationManager.IMPORTANCE_LOW))
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        val open = android.app.PendingIntent.getActivity(context, 795, android.content.Intent(context, dev.nostafobic.qefto.QeftoActivity::class.java)
            .putExtra("cloud", true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val stop = android.app.PendingIntent.getBroadcast(context, 796, android.content.Intent(context, CameraBackupStopReceiver::class.java), flags)
        val builder = Notification.Builder(context, "qefto_camera").setSmallIcon(R.drawable.ic_cloud_upload)
            .setContentTitle(notice.title).setContentText(notice.text)
            .setContentIntent(open).setCategory(Notification.CATEGORY_PROGRESS)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setProgress(100, notice.percent ?: 0, notice.percent == null)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(context, "qefto_camera").setSmallIcon(R.drawable.ic_cloud_upload)
                .setContentTitle(tr("Backing up to Qefto Cloud")).build())
            .addAction(Notification.Action.Builder(null, tr("Pause"), stop).build())
        notice.sub?.let { builder.setSubText(it) }
        // Only while files go up: the minute spent looking for new ones isn't worth a chip in the status bar.
        if (notice.percent != null) dev.nostafobic.qefto.LiveUpdate.promote(builder, tr("{}%", notice.percent))
        return builder.build()
    }

    /**
     * beta94 (owner: "if the backup is done, it doesn't show backup complete… it always shows uploading x of y"): once a
     * pass that sent anything ends, a quiet notice says how it went, in place of the running one (which goes with the
     * pass): done, or how many are left and why. It can be swiped away and goes by itself after a while.
     */
    internal fun finished(context: Context, uploaded: Int) {
        val status = statusState.value
        if (uploaded <= 0 && status.waiting <= 0) return
        val left = status.waiting.coerceAtLeast(0)
        // N-456: with a folder paused by hand not everything is in the cloud, whatever this pass has done.
        val held = BackupHolds.load(context).values.any { !it.released }
        val title = if (left == 0 && !held) tr("Backup complete") else tr("Backup paused")
        val text = when {
            left == 0 && held -> if (uploaded == 1) tr("Backed up 1 file. Some of it is paused.") else tr("Backed up {} files. Some of it is paused.", uploaded)
            left == 0 -> if (uploaded == 1) tr("Backed up 1 file. Everything is in your cloud.") else tr("Backed up {} files. Everything is in your cloud.", uploaded)
            else -> (tr("Backed up {}, {} left.", uploaded, left) + " " + told(status.message)).trim()
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("qefto_camera", tr("Folder backup"), NotificationManager.IMPORTANCE_LOW))
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            android.app.PendingIntent.getActivity(context, 794, it, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        }
        runCatching {
            manager.notify(FINISHED_ID, Notification.Builder(context, "qefto_camera").setSmallIcon(if (held) R.drawable.ic_pause else if (left == 0) R.drawable.ic_cloud else R.drawable.ic_cloud_upload)
                .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true).setOnlyAlertOnce(true).setTimeoutAfter(6 * 60 * 60_000L)
                .apply { open?.let { setContentIntent(it) } }
                .apply { if (held) addAction(Notification.Action.Builder(null, tr("Continue"), android.app.PendingIntent.getBroadcast(context, 798,
                    android.content.Intent(context, CameraBackupStopReceiver::class.java).setAction(CameraBackupStopReceiver.GO_ON), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)).build()) }.build())
        }
    }

    /** The notice a finished pass leaves ([finished]); the running one is [RunningNotices.Kind.Backup]. */
    internal const val FINISHED_ID = 794

    /** What the notification says before there's a file to count. */
    internal fun looking(context: Context): BackupNotice = if (settings(context).active) backupNotice(null, 0, null) else BackupNotice(tr("Switch"), tr("Copying what's new on this phone"), null, null)

    /** Whether any folder is backed up that isn't paused. */
    internal fun anyOpen(context: Context): Boolean = settings(context).let { s -> s.folders.any { !BackupHolds.isHeld(context, it) } || s.on && !BackupHolds.isHeld(context, BackupHolds.CAMERA) }

    internal fun rearm(context: Context) { if (wanted(context)) armTrigger(context, settings(context)) }

    /** The key a file in a backed-up folder is remembered by: its path inside that folder, size and change time. */
    fun folderKey(folder: java.io.File, file: java.io.File) = "dir:${folder.name}/${file.relativeTo(folder).invariantSeparatorsPath}:${file.length()}:${file.lastModified()}"

    /** Files in [folder] and its subfolders (hidden ones skipped), at most [limit]. */
    fun walk(folder: java.io.File, limit: Int = 20_000): List<java.io.File> =
        // An emergency file is a second copy of what's here: sending it up would only double it.
        folder.walkTopDown().onEnter { it == folder || !it.name.startsWith('.') && !dev.nostafobic.qefto.phonecopy.EmergencyContent.own(it) }.maxDepth(12)
            .filter { it.isFile && !it.name.startsWith('.') && it.length() > 0 }.take(limit).toList()
}

/** rc20: what the folder backup notification says (worked out without Android, so it's unit-tested). */
internal data class BackupNotice(val title: String, val text: String, val sub: String?, val percent: Int?)

/**
 * The notice for [pass] (null: still looking for new files), the file going now having sent [fileDone] bytes, at
 * [rate] bytes a second over the whole pass. 3.0.0: while Telegram holds it back ([limited]) the line says so, and the
 * amounts go up beside the app's name.
 */
internal fun backupNotice(pass: CameraBackup.Pass?, fileDone: Long, rate: Float?, limited: Boolean = false): BackupNotice {
    if (pass == null) return BackupNotice(tr("Folder backup"), tr("Looking for new files in your folders"), null, null)
    val title = if (pass.count == 1) tr("Backing up a file") else tr("Backing up {} of {} files", pass.index + 1, pass.count)
    val done = (pass.before + fileDone.coerceIn(0, pass.size)).coerceAtMost(pass.bytes)
    val percent = if (pass.bytes > 0) (done * 100 / pass.bytes).toInt().coerceIn(0, 100)
        else (pass.index * 100 / pass.count.coerceAtLeast(1)).coerceIn(0, 100)
    if (limited) return BackupNotice(title, told(RunningNotices.LIMITED), dev.nostafobic.qefto.bytesLine(done, pass.bytes), percent)
    val text = listOfNotNull(pass.name, dev.nostafobic.qefto.bytesLine(done, pass.bytes)).joinToString(" · ")
    return BackupNotice(title, text, dev.nostafobic.qefto.paceLine(rate, done, pass.bytes), percent)
}

/** The backup notifications' buttons (N-456): Pause on the running one ([CameraBackup.pause]), Continue on the one that says it's paused. */
class CameraBackupStopReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        // rc34: a pass sends to every folder's account; either is for all of them.
        if (intent.action == GO_ON) {
            CameraBackup.goOn(context)
            context.getSystemService(NotificationManager::class.java)?.cancel(CameraBackup.FINISHED_ID)
        } else CameraBackup.pause(context)
    }

    internal companion object { const val GO_ON = "dev.nostafobic.qefto.cloud.GO_ON" }
}

/** Runs one camera-roll backup pass in the foreground, then waits for the next new photo. */
class CameraBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val kind = RunningNotices.Kind.Backup

    override suspend fun doWork(): Result {
        // 3.0.0: with only Switch on and nothing due yet (N-456: or every folder paused), an hourly check has nothing to do, and no notification to show for it.
        // One that an ended check left behind still goes, as after any other.
        BackupHolds.releaseOld(applicationContext)
        if (!CameraBackup.anyOpen(applicationContext) && !dev.nostafobic.qefto.phonecopy.PhoneCopy.anythingDue(applicationContext)) {
            RunningNotices.begin(applicationContext, kind); RunningNotices.end(applicationContext, kind)
            CameraBackup.rearm(applicationContext)
            return Result.success()
        }
        RunningNotices.begin(applicationContext, kind)
        // 3.0.0: WorkManager is asked once; what changes after goes straight to the notification ([RunningNotices]).
        val notice = WorkNotice(applicationContext, kind) { setForeground(it) }
        try {
            runCatching { notice.show(CameraBackup.notification(applicationContext, CameraBackup.looking(applicationContext))) }
            // A new pass replaces the last one's "complete" notice.
            runCatching { applicationContext.getSystemService(NotificationManager::class.java).cancel(CameraBackup.FINISHED_ID) }
            val before = CameraBackup.status.value.lastRun
            val uploaded = coroutineScope {
                // rc20: the notification follows the pass about once a second: the file going now from its row on Backup,
                // the pass's bytes, speed and bar.
                val meter = dev.nostafobic.qefto.design.TransferMeter()
                val follow = launch { RunningNotices.follow(kind, CameraBackup.pass, { now(meter) }) { notice.show(CameraBackup.notification(applicationContext, it)) } }
                try { CameraBackup.run(applicationContext, { isStopped }) { CameraBackup.passState.value = it } }
                finally { withContext(NonCancellable) { follow.cancelAndJoin() }; CameraBackup.passState.value = null }
            }
            // Only Switch's copies were looked at: nothing new to say of the folders.
            if (CameraBackup.status.value.lastRun != before) CameraBackup.finished(applicationContext, uploaded)
        } catch (e: Exception) {
            return Result.retry()
        } finally {
            // Android's hours for this kind of work are used up (6 in 24 from Android 15): it stopped the pass itself.
            if (isStopped && Build.VERSION.SDK_INT >= 31 && stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT) RunningNotices.pausedByAndroid(applicationContext, kind)
            RunningNotices.end(applicationContext, kind)
            CameraBackup.rearm(applicationContext)
        }
        return Result.success()
    }

    /** What the notice says of the pass going now; null while there's none (still looking, or waiting for another pass). */
    private fun now(meter: dev.nostafobic.qefto.design.TransferMeter): BackupNotice? {
        val now = CameraBackup.pass.value ?: return null
        // rc34: whichever account the file goes to.
        val rows = Cloud.live().flatMap { it.transfers.value }
        val fileDone = rows.firstOrNull { it.backup && it.state == CloudTransfer.State.Running }?.done ?: 0L
        // N-456: the same sum as the ring's and the page's, over every card of the pass.
        val pass = now.over(tally(rows.asSequence(), CameraBackup.queue.value, BackupHolds.load(applicationContext)), fileDone.coerceIn(0, now.size))
        meter.add(android.os.SystemClock.elapsedRealtime(), (pass.before + fileDone.coerceIn(0, pass.size)).coerceAtMost(pass.bytes))
        return backupNotice(pass, fileDone, meter.rate, TelegramLimits.holds(upload = true))
    }

    /** What WorkManager shows for it; on Android 11 it asks before the work begins. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        RunningNotices.expect(kind)
        return WorkNotice.info(kind, CameraBackup.notification(applicationContext, CameraBackup.looking(applicationContext)))
    }
}
