package dev.nostafobic.qefto.phonecopy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.nostafobic.qefto.BackgroundSteps
import dev.nostafobic.qefto.QeftoActivity
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudPhase
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import java.util.concurrent.TimeUnit

/**
 * 3.0.0: says why a night brought nothing (docs/v3/02-switch-home.md: "If it didn't run, Qefto says why"). The check itself
 * can't: without Wi-Fi Android never starts it. This looks twice a day, without the internet and in a moment, whether one
 * got through, writes the reason into the nights, and after seven days without a copy says so once a week.
 */
class NightWatch(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        look(applicationContext)
        return Result.success()
    }

    companion object {
        private const val WORK = "qefto-switch-watch"
        private const val CHANNEL = "qefto_switch"
        internal const val NOTICE = 799

        fun ensure(context: Context) {
            val work = WorkManager.getInstance(context)
            if (!PhoneCopy.active(context)) { work.cancelUniqueWork(WORK); return }
            work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<NightWatch>(12, TimeUnit.HOURS).build())
        }

        internal fun look(context: Context, now: Long = System.currentTimeMillis()) {
            val book = SwitchBook.get(context)
            if (!PhoneCopy.active(context)) return
            val last = maxOf(book.lastRun, book.created)
            if (now - last < TimeUnit.HOURS.toMillis(20)) return
            SwitchBook.missed(context, reason(context), now)
            val told = prefs(context).getLong("told", 0L)
            if (now - last >= TimeUnit.DAYS.toMillis(Standing.OLD_DAYS) && now - told >= TimeUnit.DAYS.toMillis(7)) {
                prefs(context).edit().putLong("told", now).apply()
                notify(context, tr("No copy for {} days", TimeUnit.MILLISECONDS.toDays(now - last).toInt()), tr("Open Qefto to see why."))
            }
        }

        /**
         * Once a day, after a check that got through: has something stopped being safe since the last checkup ([CheckRun.quiet])?
         * One notification a week at most, and never twice for the same thing.
         */
        internal suspend fun daily(context: Context, now: Long = System.currentTimeMillis()) {
            val p = prefs(context)
            if (SwitchBook.get(context).checked.at <= 0 || now - p.getLong("looked", 0L) < TimeUnit.HOURS.toMillis(20)) return
            p.edit().putLong("looked", now).apply()
            val worse = CheckRun.quiet(context, now)
            if (worse.isEmpty() || now - p.getLong("worse", 0L) < TimeUnit.DAYS.toMillis(7)) return
            p.edit().putLong("worse", now).apply()
            SwitchBook.update(context) { s -> s.copy(checked = s.checked.copy(open = s.checked.open + worse.map { it.id.key })) }
            notify(context, if (worse.size == 1) tr("1 thing isn't safe any more") else tr("{} things aren't safe any more", worse.size), worse.joinToString("\n") { "${it.id.title}: ${it.words}" })
        }

        private fun prefs(context: Context) = context.getSharedPreferences("qefto.switch.watch", Context.MODE_PRIVATE)

        /** Why nothing gets through now, as far as Qefto can see. */
        internal fun reason(context: Context): String {
            val settings = CameraBackup.settings(context)
            val phase = Cloud.of(context, SwitchBook.account(context)).phase.value
            val battery = context.getSystemService(BatteryManager::class.java)
            return when {
                phase is CloudPhase.SignedOut || phase is CloudPhase.Off -> SIGNED_OUT
                phase is CloudPhase.Unlock -> LOCKED
                settings.wifiOnly && !PhoneFacts.unmetered(context) -> NO_WIFI
                settings.charging && battery?.isCharging == false -> NOT_CHARGING
                (battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100) in 1..15 -> LOW
                !BackgroundSteps.unrestricted(context) -> STOPPED
                else -> UNKNOWN
            }
        }

        internal val SIGNED_OUT = msg("signed out of Telegram")
        internal val LOCKED = msg("the cloud was locked")
        internal val NO_WIFI = msg("no Wi-Fi")
        internal val NOT_CHARGING = msg("the phone wasn't charging")
        internal val LOW = msg("the battery was low")
        internal val STOPPED = msg("the phone stopped Qefto")
        internal val FAILED = msg("Telegram didn't take the files")
        internal val UNKNOWN = msg("Android didn't start it")

        internal fun notify(context: Context, title: String, words: String) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Switch"), NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, NOTICE, Intent(context, QeftoActivity::class.java).putExtra("switch", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            runCatching { manager.notify(NOTICE, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_phone).setContentTitle(title)
                .setContentText(words.substringBefore('\n')).setStyle(Notification.BigTextStyle().bigText(words)).setContentIntent(open).setAutoCancel(true).build()) }
        }
    }
}
