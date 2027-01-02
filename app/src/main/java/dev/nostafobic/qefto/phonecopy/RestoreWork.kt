package dev.nostafobic.qefto.phonecopy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.Formatter
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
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
import dev.nostafobic.qefto.WorkNotice
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The folders of a phone that comes back: they can take hours, so this part goes on without the app, with a notification, and by itself after a restart. */
class RestoreWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val kind = RunningNotices.Kind.Restore

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!RestoreBook.get(context).going) return Result.success()
        RunningNotices.begin(context, kind)
        val notice = WorkNotice(context, kind) { setForeground(it) }
        return try {
            runCatching { notice.show(notification(context, Restore.current.value)) }
            coroutineScope {
                val follow = launch { RunningNotices.follow(kind, Restore.current, { Restore.current.value }) { notice.show(notification(context, it)) } }
                try { Restore.run(context) } finally { withContext(NonCancellable) { follow.cancelAndJoin() } }
            }
            if (!shown && RestoreBook.get(context).finished > 0) NightWatch.notify(context, tr("Your phone is back"), tr("Open Qefto to see what's left for you."))
            Result.success()
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            QeftoLog.w("switch", "The folders' way back stopped: ${e.javaClass.simpleName}"); Result.retry()
        } finally {
            if (isStopped && Build.VERSION.SDK_INT >= 31 && stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT) RunningNotices.pausedByAndroid(context, kind)
            RunningNotices.end(context, kind)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo { RunningNotices.expect(kind); return WorkNotice.info(kind, notification(applicationContext, Restore.current.value)) }

    companion object {
        private const val WORK = "qefto-switch-restore"
        private const val CHANNEL = "qefto_switch_restore"
        /** The page is on screen and says it itself. */
        @Volatile internal var shown = false

        fun begin(context: Context) {
            val request = OneTimeWorkRequestBuilder<RestoreWork>().setConstraints(Constraints.Builder().setRequiredNetworkType(if (RestoreBook.get(context).file.isEmpty()) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED).build()).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
            runCatching { WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request) }
        }

        fun stop(context: Context) { runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK) } }

        internal fun notification(context: Context, going: Restore.Going?): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Bringing a phone back"), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(context, 790, Intent(context, QeftoActivity::class.java).putExtra("switch", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val of = going?.of ?: 0
            val percent = if (going != null && of > 0) (going.done * 100L / of).toInt().coerceIn(0, 100) else null
            val builder = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_phone).setContentTitle(tr("Bringing back your {}", RestoreBook.get(context).label))
                .setContentText(when {
                    going == null -> tr("Folders")
                    going.paused -> told(going.why).ifBlank { tr("It stands still. What's done stays done.") }
                    going.bytes > 0 -> tr("{} of {} files, {} to go", count(going.done), count(of), num(Formatter.formatShortFileSize(context, going.bytes)))
                    else -> tr("{} of {}", count(going.done), count(of))
                }).setContentIntent(open).setCategory(Notification.CATEGORY_PROGRESS).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .setProgress(100, percent ?: 0, percent == null).setVisibility(Notification.VISIBILITY_PRIVATE)
            if (percent != null) LiveUpdate.promote(builder, tr("{}%", percent))
            return builder.build()
        }
    }
}
