package dev.nostafobic.qefto

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.work.ForegroundInfo
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * 3.0.0 part 1: the one owner of the notifications that say something is going: the cloud's uploads and downloads, a
 * folder backup, and video downloads (from the Queue, or at their set time). Three places each did it their own way, and
 * two faults came of it:
 *
 * **A notice that froze, or stayed at 100%.** A folder backup and a set download run inside WorkManager's own service.
 * When the phone ends Qefto in the middle of one, Android starts that service again by itself and hands it its last
 * notices again, with no work behind them. It stands there until the next backup ends, and WorkManager takes it for the
 * current one: everything the next backup says is drawn over by it at once. A last notice that reaches the service just
 * after its stop stays the same way. So:
 * - what an ended Qefto left is taken down when Qefto starts, before such work begins and after it ends ([clear]);
 * - WorkManager is asked for its service once for each run ([WorkNotice]), and what changes goes straight to the
 *   notification. (It was asked again every second, and Android kept every one of those to hand over again.)
 *
 * **An update that got lost.** Android drops updates that come too quickly and says nothing, and one it refused counted as
 * shown. [follow] sends at most one a second, always the newest, tries a refused one again, and now and then sends what
 * already shows once more, so a dropped one is made good.
 */
internal object RunningNotices {
    enum class Kind(val id: Int, val byWorkManager: Boolean = false) {
        Cloud(781), Downloads(101), Files(797), Backup(793, byWorkManager = true), SetDownloads(791, byWorkManager = true), Restore(790, byWorkManager = true), Emergency(789, byWorkManager = true)
    }

    /** "Paused by Android. Open Qefto to go on." */
    internal const val PAUSED_ID = 798
    /** "2 uploads paused", with Continue ([pausedByHand]). */
    internal const val PAUSED_UPLOADS_ID = 787
    private const val TICK_MS = 1_000L
    /** Looked at again this long after a start or an end: Android and WorkManager do their part a moment later. */
    private val LATER_MS = longArrayOf(2_000, 15_000)
    /** How long work that is about to begin keeps its notice from being taken down (see [expect]). */
    private const val EXPECTED_MS = 60_000L
    /** WorkManager's service. It has no public name; `RunningNoticesTest` checks that it's still called this. */
    internal const val WORK_SERVICE = "androidx.work.impl.foreground.SystemForegroundService"

    private val lock = Any()
    private val going = IntArray(Kind.entries.size)
    private val expected = LongArray(Kind.entries.size) { Long.MIN_VALUE / 2 }
    @Volatile private var paused: Set<Kind> = emptySet()

    fun going(kind: Kind): Boolean = synchronized(lock) { going[kind.ordinal] > 0 }

    private fun idle(kind: Kind) = going[kind.ordinal] == 0 && SystemClock.elapsedRealtime() - expected[kind.ordinal] > EXPECTED_MS

    /** [kind]'s work begins: call before its notice is shown. */
    fun begin(context: Context, kind: Kind) = synchronized(lock) {
        // WorkManager's service starts clean, or it would go on showing what was left.
        if (kind.byWorkManager) takeDown(context)
        going[kind.ordinal]++
        QeftoLog.i("notice", "${kind.name}: started")
    }

    /** Android let [kind] into the foreground, so it isn't paused any more. */
    fun allowed(context: Context, kind: Kind) = synchronized(lock) {
        if (kind in paused) { paused = paused - kind; if (paused.isEmpty()) manager(context)?.cancel(PAUSED_ID) }
    }

    /** [kind]'s work is over, however it went: nothing of its notice stays. */
    fun end(context: Context, kind: Kind) {
        synchronized(lock) {
            going[kind.ordinal] = (going[kind.ordinal] - 1).coerceAtLeast(0)
            expected[kind.ordinal] = Long.MIN_VALUE / 2
            QeftoLog.i("notice", "${kind.name}: ended")
        }
        clearLater(context)
    }

    /** WorkManager asked what [kind] will show before it began (Android 11 does, for Back up now): it's on its way. */
    fun expect(kind: Kind) = synchronized(lock) { expected[kind.ordinal] = SystemClock.elapsedRealtime() }

    /** At the process's start: what stood in the shade when the phone ended Qefto goes, now and once Android has handed it over. */
    fun start(context: Context) { clear(context); clearLater(context) }

    private fun clearLater(context: Context) {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        LATER_MS.forEach { main.postDelayed({ clear(app) }, it) }
    }

    /** Takes down every running notice with nothing running behind it, and the service it came from. */
    fun clear(context: Context) = synchronized(lock) { takeDown(context) }

    private fun takeDown(context: Context) {
        if (Kind.entries.none { it.byWorkManager && !idle(it) }) {
            // An app can't cancel a notification that belongs to a running service: the service has to go.
            val left = runCatching { context.stopService(Intent().setClassName(context, WORK_SERVICE)) }.getOrDefault(false)
            if (left) QeftoLog.i("notice", "A notice with nothing running behind it was taken down")
        }
        val manager = manager(context) ?: return
        Kind.entries.filter(::idle).forEach { kind -> runCatching { manager.cancel(kind.id) } }
    }

    /**
     * Keeps [kind]'s notice in step until it's cancelled. [read] says what it should show now; it's asked when [changes]
     * has news and once a second (a speed falls and a limit ends without any). [show] puts it up, and throws when Android
     * refuses it.
     */
    suspend fun <N : Any> follow(kind: Kind, changes: Flow<*>, read: () -> N?, clock: () -> Long = SystemClock::elapsedRealtime,
        show: suspend (N) -> Unit): Unit = coroutineScope {
        val pace = NoticePace()
        merge(changes.map { }, flow { while (true) { emit(Unit); delay(TICK_MS) } }).conflate().collect {
            var notice = read() ?: return@collect
            val wait = pace.wait(notice.toString(), clock()) ?: return@collect
            // The newest one goes out, not the one that had to wait.
            if (wait > 0) { delay(wait); notice = read() ?: return@collect }
            try {
                show(notice)
                if (pace.sent(notice.toString(), clock())) QeftoLog.i("notice", "${kind.name}: shown again")
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (pace.refused(clock()) == 1) QeftoLog.w("notice", "${kind.name}: Android refused it (${e.javaClass.simpleName}); trying again")
            }
        }
    }

    /** Whether Android refused a service because this kind of work had its hours for the day (6 in 24, Android 15 and newer). */
    fun outOfTime(error: Throwable?): Boolean = Build.VERSION.SDK_INT >= 35 &&
        generateSequence(error) { it.cause }.take(6).any { it is ForegroundServiceStartNotAllowedException && it.message.orEmpty().contains("time limit", ignoreCase = true) }

    /** Android's hours for [kind] are used up: say so, and that opening Qefto is enough to go on ([opened]). */
    fun pausedByAndroid(context: Context, kind: Kind) {
        val first = synchronized(lock) { (kind !in paused).also { paused = paused + kind } }
        if (!first) return
        QeftoLog.i("notice", "${kind.name}: paused, Android's time limit for work in the background is reached")
        val manager = manager(context) ?: return
        runCatching {
            manager.createNotificationChannel(NotificationChannel(PAUSED_CHANNEL, tr("Paused transfers"), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(context, PAUSED_ID, Intent(context, QeftoActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.notify(PAUSED_ID, Notification.Builder(context, PAUSED_CHANNEL).setSmallIcon(R.drawable.ic_pause)
                .setContentTitle(tr("Paused by Android")).setContentText(tr("Open Qefto to go on."))
                .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_STATUS).build())
        }
    }

    /**
     * [count] uploads were paused from the notification (N-456): one quiet notice stays in its place, with Continue. [open]: some
     * of them need Qefto itself first (the Safe is locked, or the account couldn't be opened).
     */
    fun pausedByHand(context: Context, count: Int, open: Boolean) {
        if (count <= 0) return goesOn(context)
        val manager = manager(context) ?: return
        runCatching {
            manager.createNotificationChannel(NotificationChannel(PAUSED_CHANNEL, tr("Paused transfers"), NotificationManager.IMPORTANCE_LOW))
            val page = PendingIntent.getActivity(context, PAUSED_UPLOADS_ID, Intent(context, QeftoActivity::class.java).putExtra("cloud", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.notify(PAUSED_UPLOADS_ID, Notification.Builder(context, PAUSED_CHANNEL).setSmallIcon(R.drawable.ic_pause)
                .setContentTitle(if (count == 1) tr("1 upload paused") else tr("{} uploads paused", count))
                .setContentText(if (open) tr("Open Qefto to go on.") else tr("What was sent is kept for 7 days."))
                .setContentIntent(page).setAutoCancel(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_STATUS)
                .apply { if (!open) addAction(Notification.Action.Builder(null, tr("Continue"), PendingIntent.getForegroundService(context, PAUSED_UPLOADS_ID,
                    Intent(context, dev.nostafobic.qefto.cloud.CloudService::class.java).setAction(dev.nostafobic.qefto.cloud.CloudService.GO_ON),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()) }.build())
        }
    }

    /** Nothing is paused any more, or it goes on: the quiet notice goes. */
    fun goesOn(context: Context) { manager(context)?.cancel(PAUSED_UPLOADS_ID) }

    /** Qefto is on screen, which starts Android's count again: what it paused goes on. */
    fun opened(context: Context) {
        val kinds = synchronized(lock) { paused.also { paused = emptySet() } }
        manager(context)?.cancel(PAUSED_ID)
        dev.nostafobic.qefto.cloud.CloudService.goOn(context)
        dev.nostafobic.qefto.files.FileJobService.goOn(context)
        if (Kind.Backup in kinds) dev.nostafobic.qefto.cloud.CameraBackup.runNow(context)
        if (Kind.Restore in kinds && dev.nostafobic.qefto.phonecopy.RestoreBook.get(context).going) dev.nostafobic.qefto.phonecopy.RestoreWork.begin(context)
        if (Kind.Emergency in kinds && dev.nostafobic.qefto.phonecopy.EmergencyBook.get(context).making != null) dev.nostafobic.qefto.phonecopy.EmergencyWork.begin(context)
        if (Kind.Downloads in kinds || Kind.SetDownloads in kinds) runCatching { DownloadService.start(context) }
    }

    private const val PAUSED_CHANNEL = "qefto_paused"

    private fun manager(context: Context): NotificationManager? = context.getSystemService(NotificationManager::class.java)

    /** Nothing going and nothing paused, as in a new process (tests). */
    internal fun forget() = synchronized(lock) { going.fill(0); expected.fill(Long.MIN_VALUE / 2); paused = emptySet() }

    /** What a notice says while Telegram holds uploads or downloads back. */
    internal val LIMITED = msg("Telegram is limiting the speed. It goes on by itself.")
}

/** When a running notice may go out: at most once a second, a refused one again, and one that shows once more now and then. */
internal class NoticePace(private val every: Long = 1_000, private val again: Long = 10_000, private val patience: Long = 15_000) {
    private var shown: String? = null
    private var at = Long.MIN_VALUE / 2
    private var refusals = 0
    private var tryAt = 0L

    /** How long until [key] may go out (0: now), or null when it's what shows. */
    fun wait(key: String, now: Long): Long? = when {
        refusals > 0 -> (tryAt - now).coerceAtLeast(0)
        key == shown -> if (now - at >= again) 0 else null
        else -> (at + every - now).coerceAtLeast(0)
    }

    /** [key] went out; true when Android had refused it before. */
    fun sent(key: String, now: Long): Boolean = (refusals > 0).also { shown = key; at = now; refusals = 0 }

    /** Android refused it: tried again after one second, then two, four… Returns how many times in a row. */
    fun refused(now: Long): Int {
        refusals++
        tryAt = now + minOf(patience, every shl (refusals - 1).coerceAtMost(10))
        return refusals
    }
}

/**
 * The running notice of work WorkManager runs. [ask] (the worker's `setForeground`) puts up the first one, which also keeps
 * the work going past ten minutes; the rest go straight to the notification.
 */
internal class WorkNotice(private val context: Context, private val kind: RunningNotices.Kind, private val ask: suspend (ForegroundInfo) -> Unit) {
    /** Whether WorkManager's service holds the work. */
    var held = false
        private set

    suspend fun show(notification: Notification) {
        if (held) { context.getSystemService(NotificationManager::class.java).notify(kind.id, notification); return }
        try { ask(info(kind, notification)); held = true; RunningNotices.allowed(context, kind) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (RunningNotices.outOfTime(e)) RunningNotices.pausedByAndroid(context, kind)
            throw e
        }
    }

    companion object {
        fun info(kind: RunningNotices.Kind, notification: Notification) = ForegroundInfo(kind.id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
