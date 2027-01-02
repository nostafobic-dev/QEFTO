package dev.nostafobic.qefto.cloud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.content.ContextCompat
import dev.nostafobic.qefto.QeftoActivity
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.RunningNotices
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps cloud uploads and downloads running while QEFTO is in the background, with one quiet notification showing
 * what's moving. It stops itself when the queue is empty (nobody else stops it, 376).
 */
class CloudService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watch: Job? = null
    /** beta96 (owner: "there is no live progress notification with a timer/speed for cloud uploads"): the speed of the one moving. */
    private var meter = dev.nostafobic.qefto.design.TransferMeter()
    private var meterFor: String? = null
    /**
     * 376 (N-382): the newest start this service was handed. It only ever stops for that one: Android then keeps it when
     * a newer start is on its way (the next photo, asked for as the last one ends). Stopped whatever was asked, that start
     * was lost, and Android closes an app whose foreground service goes before it entered the foreground.
     */
    private var lastStart = 0
    /** Accounts are being opened for a Continue (N-456): nothing goes yet, and the service stays all the same. */
    private var waking = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // rc32 (N-305): every account's transfers stop, and the notice shows them all. N-456: uploads pause, and a quiet notice offers Continue.
        if (intent?.action == STOP_ALL) {
            Cloud.live().forEach { it.pauseTransfers() }
            RunningNotices.pausedByHand(this, Cloud.live().sumOf { c -> c.transfers.value.count { it.state == CloudTransfer.State.Paused } }, open = false)
            stopSelf(startId); return START_NOT_STICKY
        }
        if (intent?.action == GO_ON) waking = true
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Cloud transfers"), NotificationManager.IMPORTANCE_LOW))
        if (!running) { running = true; RunningNotices.begin(this, KIND) }
        // 3.0.0: what goes now, not "Preparing…", when the service is started again in the middle of something.
        runCatching { startForeground(KIND.id, notification(now() ?: PREPARING), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
            .onSuccess { RunningNotices.allowed(this, KIND) }
            .onFailure {
                QeftoLog.w("cloud", "The transfers' service couldn't enter the foreground", it)
                if (RunningNotices.outOfTime(it)) RunningNotices.pausedByAndroid(this, KIND)
                stopSelf(startId); return START_NOT_STICKY
            }
        // Apart from what follows the notice, which the next start replaces.
        if (intent?.action == GO_ON) scope.launch {
            try { continueAll() } finally { waking = false; if (now() == null) stopSelf(lastStart) }
        }
        // Looked at afresh for every start: one handed over after its transfer ended would find nobody to stop it.
        watch?.cancel()
        watch = scope.launch {
            launch { Cloud.allTransfers().collectLatest { list -> if (!waking && noticeRows(list).isEmpty()) stopSelf(lastStart) } }
            RunningNotices.follow(KIND, Cloud.allTransfers(), ::now) { manager.notify(KIND.id, notification(it)) }
        }
        return START_NOT_STICKY
    }

    /** Continue on the quiet notice: every paused upload goes on, also when Qefto was closed in between and its accounts have to open first. */
    private suspend fun continueAll() {
        val cloudsPaused = withContext(Dispatchers.IO) { CloudAccounts.all(this@CloudService).map { Cloud.of(this@CloudService, it) }.filter { it.paused.all().isNotEmpty() } }
        var all = true
        for (cloud in cloudsPaused) {
            cloud.resume()
            if (!cloud.awaitReady(WAKE_MS)) { all = false; continue }
            cloud.restorePaused(CloudSpace.Cloud)
            if (!cloud.goOn(cloud.transfers.value.filter { it.state == CloudTransfer.State.Paused }.map { it.id })) all = false
            // The Safe's aren't even listed before it's open.
            if (cloud.safeEngine == null && cloud.paused.all().any { it.space == CloudSpace.Safe }) all = false
        }
        if (all) RunningNotices.goesOn(this) else RunningNotices.pausedByHand(this, withContext(Dispatchers.IO) { cloudsPaused.sumOf { it.paused.all().size } }, open = true)
    }

    /** What the notice should say now; null when nothing moves (the service is about to go). */
    private fun now(): CloudNotice? {
        val active = noticeRows(Cloud.live().flatMap { it.transfers.value })
        val current = active.firstOrNull { it.state == CloudTransfer.State.Running } ?: active.firstOrNull() ?: return null
        val going = current.state == CloudTransfer.State.Running
        if (meterFor != current.id) { meterFor = current.id; meter = dev.nostafobic.qefto.design.TransferMeter() }
        if (going) meter.add(android.os.SystemClock.elapsedRealtime(), current.done)
        return cloudNotice(current, active.size - 1, if (going) meter.rate else null, TelegramLimits.holds(current.upload), pauses = active.all { it.pausable })
    }

    /**
     * rc4 (owner: QEFTO Cloud's notice ran over three lines; "like Brave's"): the file as the title, "18 MB / 2.98 GB"
     * under it, the speed and time left beside the app's name, the bar, and Cancel; a Live Update on Android 16.
     */
    private fun notification(notice: CloudNotice): Notification {
        val open = PendingIntent.getActivity(this, KIND.id, Intent(this, QeftoActivity::class.java).putExtra("cloud", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (notice.upload) R.drawable.ic_cloud_upload else R.drawable.ic_cloud)
            .setContentTitle(notice.title)
            .setContentText(notice.text.ifBlank { null })
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            // On the lock screen, where it now sits as a Live Update, without the file's name.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(this, CHANNEL).setSmallIcon(if (notice.upload) R.drawable.ic_cloud_upload else R.drawable.ic_cloud)
                .setContentTitle(if (notice.upload) tr("Uploading to Qefto Cloud") else tr("Downloading from Qefto Cloud")).build())
            .apply { if (notice.sub != null) setSubText(notice.sub) }
            .addAction(Notification.Action.Builder(null, if (notice.pauses) tr("Pause") else tr("Cancel"), PendingIntent.getService(this, KIND.id + 1,
                Intent(this, CloudService::class.java).setAction(STOP_ALL), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build())
            .apply { if (notice.percent != null) setProgress(100, notice.percent, false) else setProgress(0, 0, true) }
        dev.nostafobic.qefto.LiveUpdate.promote(builder, notice.percent?.let { tr("{}%", it) })
        return builder.build()
    }

    /** Android's limit for this kind of service (6 hours a day in the background): it goes, or Android closes Qefto. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        RunningNotices.pausedByAndroid(this, KIND)
        stopSelf(lastStart)
    }

    override fun onDestroy() {
        scope.cancel()
        if (running) { running = false; RunningNotices.end(this, KIND) }
        super.onDestroy()
    }

    private fun CoroutineScope.cancel() = (coroutineContext[Job])?.cancel()

    companion object {
        private const val CHANNEL = "qefto_cloud"
        private val KIND = RunningNotices.Kind.Cloud
        private val PREPARING get() = CloudNotice(tr("Preparing…"), "", null, null, true)
        private const val STOP_ALL = "dev.nostafobic.qefto.cloud.STOP_ALL"
        private const val WAKE_MS = 60_000L
        /** The quiet notice's Continue ([RunningNotices.pausedByHand]). */
        internal const val GO_ON = "dev.nostafobic.qefto.cloud.GO_ON"

        fun start(context: Context) { runCatching { ContextCompat.startForegroundService(context, Intent(context, CloudService::class.java)) } }

        /** Whether the service is running in this process now. */
        @Volatile var running = false
            private set

        /** 3.0.0: transfers that lost their service in the background (Android's time limit, a start it refused) get it back. */
        fun goOn(context: Context) { if (!running && noticeRows(Cloud.live().flatMap { it.transfers.value }).isNotEmpty()) start(context) }
    }
}

/**
 * The transfers the cloud notification follows: those going or waiting, except a folder backup's (rc20: those are on
 * the backup's own notification, with the whole pass's bar, not twice).
 */
internal fun noticeRows(list: List<CloudTransfer>) =
    list.filter { !it.backup && (it.state == CloudTransfer.State.Running || it.state == CloudTransfer.State.Waiting) }

/** What the cloud transfer notification says (rc4), worked out without Android so it's unit-tested. */
internal data class CloudNotice(val title: String, val text: String, val sub: String?, val percent: Int?, val upload: Boolean,
    /** Everything it's about can be paused, so that's what its button does (N-456). */ val pauses: Boolean = false)

/**
 * [current] as Brave would say it: its name; "18 MB / 2.98 GB" (and how many more wait); "9.8 MB/s · 3 min left" by
 * the app's name. 3.0.0: while Telegram holds it back ([slowed]) the line says so, and the amounts go up beside the
 * app's name, so a notice that hardly moves isn't taken for a stuck one.
 */
internal fun cloudNotice(current: CloudTransfer, more: Int, rate: Float?, slowed: Boolean, pauses: Boolean = false): CloudNotice {
    val waiting = current.state == CloudTransfer.State.Waiting
    val bytes = if (waiting) tr("Waiting") else dev.nostafobic.qefto.bytesLine(current.done, current.total)
    val others = if (more > 0) tr("{} more", more) else null
    val pace = if (waiting) null else dev.nostafobic.qefto.paceLine(rate, current.done, current.total)
    val text = if (slowed) told(RunningNotices.LIMITED) else listOfNotNull(bytes, others).joinToString(" · ")
    val sub = (if (slowed) listOfNotNull(bytes, others) else listOfNotNull(pace)).joinToString(" · ").ifBlank { null }
    val percent = current.fraction?.let { (it * 100).toInt().coerceIn(0, 100) }
    return CloudNotice(current.name, text, sub, if (waiting) null else percent, current.upload, pauses)
}
