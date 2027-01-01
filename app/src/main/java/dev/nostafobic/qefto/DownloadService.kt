package dev.nostafobic.qefto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DownloadService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var runner: Job? = null
    private var watcher: Job? = null
    /** 376 (N-382): the newest start handed over, the only one this stops for (see CloudService). */
    private var lastStart = 0
    private var begun = false
    /** Android's time limit came: nothing new starts. */
    private var outOfTime = false
    private val captionQueue = linkedSetOf<String>()
    /** Jobs this run worked on, for the result left behind when the queue is done. */
    private val ran = linkedSetOf<String>()
    private val store by lazy { GrabStore.get(this) }
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        DownloadNotifications.channels(this)
        if (!begun) { begun = true; RunningNotices.begin(this, KIND) }
        // Re-show the current job, not a placeholder, when Cancel or a subtitle retry restarts the service.
        runCatching { startForeground(KIND.id, DownloadNotifications.live(this, DownloadNotice.of(store.downloads.value)), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
            .onSuccess { outOfTime = false; RunningNotices.allowed(this, KIND) }
            .onFailure {
                // 3.0.0: as the cloud's service does. What waits stays in the Queue until Qefto is opened.
                QeftoLog.w("download", "The downloads' service couldn't enter the foreground", it)
                if (RunningNotices.outOfTime(it)) RunningNotices.pausedByAndroid(this, KIND)
                if (runner?.isActive != true) { stopSelf(startId); return START_NOT_STICKY }
            }
        val id = intent?.getStringExtra("job")
        if (id != null) when (intent.action) {
            ACTION_CANCEL -> cancelJob(this, id)
            ACTION_CAPTION -> captionQueue.add(id)
        }
        if (watcher == null) watcher = scope.launch {
            RunningNotices.follow(KIND, store.downloads, { DownloadNotice.of(store.downloads.value) }) { manager.notify(KIND.id, DownloadNotifications.live(this@DownloadService, it)) }
        }
        if (runner?.isActive != true) runner = scope.launch {
            while (!outOfTime) {
                val unmetered = DownloadScheduler.unmetered(this@DownloadService)
                val queued = store.downloads.value.lastOrNull { DownloadScheduler.ready(it, System.currentTimeMillis(), unmetered) }
                val caption = captionQueue.firstOrNull()
                when {
                    queued != null -> {
                        ran += queued.id
                        withContext(Dispatchers.IO) { MediaEngine.download(this@DownloadService, queued, store) }
                    }
                    caption != null -> {
                        captionQueue.remove(caption)
                        ran += caption
                        store.get(caption)?.let { withContext(Dispatchers.IO) { MediaEngine.retryCaptions(this@DownloadService, it, store) } }
                    }
                    else -> break
                }
            }
            // Jobs waiting for a time or for Wi-Fi are handed to WorkManager.
            DownloadScheduler.schedule(this@DownloadService)
            finish()
            DownloadNotifications.result(this@DownloadService, store.downloads.value.filter { it.id in ran })
            ran.clear()
        }
        return START_NOT_STICKY
    }

    /** Stops updating first, so no ongoing notification can be posted after the service has let go of it. */
    private fun finish() {
        watcher?.cancel()
        watcher = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStart)
    }

    /**
     * Android's limit for this kind of service (6 hours in 24 in the background). 3.0.0: the download going now waits in
     * the Queue with what it has, and goes on when Qefto is opened (it was put under Failed and began again from nothing).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        outOfTime = true
        pauseNow(store)
        RunningNotices.pausedByAndroid(this, KIND)
        finish()
    }

    override fun onDestroy() {
        scope.cancel()
        if (begun) { begun = false; RunningNotices.end(this, KIND) }
        super.onDestroy()
    }

    companion object {
        private val KIND = RunningNotices.Kind.Downloads
        internal const val ACTION_CANCEL = "grab.cancel"
        private const val ACTION_CAPTION = "grab.captions"

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))

        fun retryCaptions(context: Context, id: String) = ContextCompat.startForegroundService(context,
            Intent(context, DownloadService::class.java).setAction(ACTION_CAPTION).putExtra("job", id))

        /**
         * Stops job [id]. rc7 (owner: "if I stop a download manually, then don't put them into the failed section"):
         * one the user stops leaves the queue. What Android stops waits in it ([pauseNow]).
         */
        fun cancelJob(context: Context, id: String) {
            val store = GrabStore.get(context)
            val item = store.get(id) ?: return
            if (item.state == JobState.QUEUED) {
                store.drop(id)
                // What one Android paused had so far.
                MediaEngine.dropWork(context, id)
            } else if (item.state.active) {
                store.update(id) { it.copy(status = CANCELLING) }
                MediaEngine.cancel(id)
            }
        }

        /** Android stops the download going now: back into the queue, with what it has so far. */
        internal fun pauseNow(store: GrabStore) {
            store.downloads.value.firstOrNull { it.state == JobState.DOWNLOADING || it.state == JobState.PROCESSING }?.let { MediaEngine.pause(it.id) }
        }

        internal val PAUSED_BY_ANDROID = msg("Paused by Android. Open Qefto to go on.")

        internal val STOPPED_BY_ANDROID = msg("Android stopped this download before it finished. You can retry.")
        /** The status of a job being stopped (the Queue's Cancel waits meanwhile). */
        internal val CANCELLING = msg("Cancelling…")
    }
}

/**
 * QEFTO's single live download notification (also used by scheduled downloads) and the short result left when the
 * queue is done. Content comes from [DownloadNotice], so the rules are unit-tested.
 */
internal object DownloadNotifications {
    private const val RESULT = 102
    private const val CHANNEL = "grab_downloads"
    private const val RESULTS = "grab_results"
    /** Scheduled downloads used their own channel before beta05; they share the live notification now. */
    private const val OLD_SCHEDULED = "qefto_scheduled"

    fun channels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Download progress"), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(RESULTS, tr("Finished downloads"), NotificationManager.IMPORTANCE_LOW))
        manager.deleteNotificationChannel(OLD_SCHEDULED)
    }

    fun live(context: Context, notice: DownloadNotice): Notification {
        val build = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle(notice.title).setContentText(notice.text).setSubText(notice.subText)
            .setContentIntent(open(context, notice.job, 0)).setCategory(Notification.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true).setOngoing(true).setShowWhen(false)
        // Android 12+ may hold a new foreground notification back for 10 s; downloads should show at once.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) build.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (notice.job != null) build.setProgress(100, notice.percent ?: 0, notice.percent == null)
        // rc4: a Live Update on Android 16 (a chip with how far it is in the status bar).
        if (notice.job != null) LiveUpdate.promote(build, notice.chip)
        if (notice.cancellable && notice.job != null) {
            val cancel = PendingIntent.getService(context, notice.job.hashCode(), Intent(context, DownloadService::class.java)
                .setAction(DownloadService.ACTION_CANCEL).putExtra("job", notice.job), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            build.addAction(Notification.Action.Builder(null, tr("Cancel"), cancel).build())
        }
        return build.build()
    }

    /** Leaves one quiet, dismissable summary of what finished. Cancelled jobs aren't reported back. */
    fun result(context: Context, finished: List<DownloadJob>) {
        val result = DownloadNotice.result(finished) ?: return
        context.getSystemService(NotificationManager::class.java).notify(RESULT, Notification.Builder(context, RESULTS)
            .setSmallIcon(R.drawable.ic_download).setContentTitle(result.title).setContentText(result.text)
            .setContentIntent(open(context, result.job, 1)).setAutoCancel(true).build())
    }

    /** Opens the Queue on [job] (QeftoActivity is singleTop, so an open app just switches tab). */
    private fun open(context: Context, job: String?, request: Int) = PendingIntent.getActivity(context, request,
        Intent(context, QeftoActivity::class.java).putExtra("queue", true).putExtra("job", job),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}
