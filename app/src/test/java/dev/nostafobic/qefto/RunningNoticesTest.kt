package dev.nostafobic.qefto

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.foreground.SystemForegroundDispatcher
import androidx.work.impl.model.WorkGenerationalId
import dev.nostafobic.qefto.RunningNotices.Kind
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudService
import dev.nostafobic.qefto.cloud.CloudTransfer
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.CameraBackupWorker
import dev.nostafobic.qefto.cloud.TelegramLimits
import dev.nostafobic.qefto.cloud.backupNotice
import dev.nostafobic.qefto.cloud.cloudNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 3.0.0 part 1, points 1 and 2: notices that froze or stayed at 100%, updates that got lost, and Android's time limit. The
 * two faults are shown first as they were, on WorkManager's own service, then gone. [Phone] is Android's side: it hands
 * starts and stops to that service, and when it ended Qefto it starts the service again with its last notices.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RunningNoticesTest {
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Before fun start() {
        RunningNotices.forget()
        runCatching { WorkManager.getInstance(app) }.onFailure { WorkManager.initialize(app, Configuration.Builder().build()) }
        manager.createNotificationChannel(NotificationChannel("qefto_camera", "Folder backup", NotificationManager.IMPORTANCE_LOW))
        TelegramLimits.until.value = 0; TelegramLimits.slowed.value = 0
        cloud.transferState.value = emptyList()
        pass(20_000)
        while (shadowOf(app).nextStartedService != null) Unit
        while (shadowOf(app).nextStoppedService != null) Unit
    }

    @After fun end() {
        scope.cancel(); cloud.transferState.value = emptyList(); TelegramLimits.until.value = 0; TelegramLimits.slowed.value = 0
        pass(20_000); RunningNotices.forget()
    }

    private val cloud get() = Cloud.get(app)
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun notice(text: String): Notification = Notification.Builder(app, "qefto_camera").setSmallIcon(R.drawable.ic_cloud_upload).setContentTitle(text).build()
    private val Notification?.title get() = this?.extras?.getString(Notification.EXTRA_TITLE)

    @Suppress("UNCHECKED_CAST") private val workService get() = Class.forName(RunningNotices.WORK_SERVICE) as Class<Service>

    /** Android, as far as WorkManager's service goes. */
    private inner class Phone {
        private var service: ServiceController<Service>? = null

        /** Hands over what was asked for: stops first (a run asks for its stop before its start). */
        fun hand() {
            while (true) {
                val stop = shadowOf(app).nextStoppedService ?: break
                if (stop.component?.className == RunningNotices.WORK_SERVICE) down()
            }
            while (true) {
                val start = shadowOf(app).nextStartedService ?: break
                if (start.component?.className == RunningNotices.WORK_SERVICE) give(start)
            }
        }

        private fun give(intent: Intent) {
            val to = service ?: Robolectric.buildService(workService).create().also { service = it }
            to.withIntent(intent).startCommand(0, 1)
            if (shadowOf(to.get()).isStoppedBySelf) down()
        }

        private fun down() { service?.destroy(); service = null; manager.cancel(Kind.Backup.id) }

        /** The phone ended Qefto during a backup whose notice was [last]; Android starts the service again and hands it over. */
        fun endedDuring(last: String) = give(SystemForegroundDispatcher.createNotifyIntent(app, WorkGenerationalId("an-earlier-backup", 0),
            ForegroundInfo(Kind.Backup.id, notice(last), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)))

        fun stopped() = give(SystemForegroundDispatcher.createStopForegroundIntent(app))

        /** What stands in the shade for the backup. A running service's notice can't be cancelled, so it counts while the service is up. */
        val shown: String? get() = (shadowOf(manager).getNotification(Kind.Backup.id) ?: service?.let { shadowOf(it.get()).lastForegroundNotification }).title
        val up get() = service != null

        fun until(what: String, done: () -> Boolean) {
            repeat(400) { hand(); pass(5); if (done()) return; Thread.sleep(5) }
            throw AssertionError("$what (shown: $shown, service up: $up)")
        }
    }

    /** A backup's notice as it was up to 2.2.2: every change goes through WorkManager. */
    class AsItWas(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            says.first { text ->
                if (text != OVER) { setForeground(ForegroundInfo(Kind.Backup.id, Notification.Builder(applicationContext, "qefto_camera")
                    .setSmallIcon(R.drawable.ic_cloud_upload).setContentTitle(text).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)); said = text }
                text == OVER
            }
            return Result.success()
        }
    }

    /** And as it is: the same parts as [CameraBackupWorker], with something to say. */
    class AsItIs(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            RunningNotices.begin(applicationContext, Kind.Backup)
            val notice = WorkNotice(applicationContext, Kind.Backup) { asked++; setForeground(it) }
            try {
                coroutineScope {
                    val follow = launch { RunningNotices.follow(Kind.Backup, says, { says.value.takeIf { it != OVER } }, clock = System::currentTimeMillis.let { { it() * 1_000 } }) {
                        notice.show(Notification.Builder(applicationContext, "qefto_camera").setSmallIcon(R.drawable.ic_cloud_upload).setContentTitle(it).build()); said = it
                    } }
                    says.first { it == OVER }
                    follow.cancelAndJoin()
                }
            } finally { RunningNotices.end(applicationContext, Kind.Backup) }
            return Result.success()
        }
    }

    private companion object {
        const val OVER = "over"
        val says = MutableStateFlow("")
        @Volatile var said = ""
        @Volatile var asked = 0
    }

    private inline fun <reified W : CoroutineWorker> run(first: String): java.util.UUID {
        says.value = first; said = ""; asked = 0
        return OneTimeWorkRequestBuilder<W>().build().also { WorkManager.getInstance(app).enqueue(it) }.id
    }

    private fun finished(id: java.util.UUID) = WorkManager.getInstance(app).getWorkInfoById(id).get(5, java.util.concurrent.TimeUnit.SECONDS)?.state?.isFinished == true

    // ---- The two faults, as they were -----------------------------------------------------------------------------

    @Test fun asItWasAnEndedBackupsNoticeIsDrawnOverTheNextOnes() {
        val phone = Phone()
        phone.endedDuring("3 of 40 files")
        assertEquals("3 of 40 files", phone.shown)
        val id = run<AsItWas>("1 of 7 files")
        phone.until("the next backup runs") { said == "1 of 7 files" }
        phone.until("its notices are handed over") { said == "1 of 7 files" }
        assertEquals("the backup goes on, its notice doesn't", "3 of 40 files", phone.shown)
        says.value = "6 of 7 files"
        phone.until("it says more") { said == "6 of 7 files" }; phone.hand()
        assertEquals("3 of 40 files", phone.shown)
        says.value = OVER
        phone.until("it ends") { finished(id) }
    }

    @Test fun asItWasNothingTakesAnEndedBackupsNoticeDown() {
        val phone = Phone()
        phone.endedDuring("40 of 40 files")
        pass(3_600_000); phone.hand()
        assertEquals("an hour later it still stands", "40 of 40 files", phone.shown)
        assertTrue(phone.up)
    }

    @Test fun asItWasALastNoticeJustAfterTheStopStays() {
        val phone = Phone()
        phone.endedDuring("39 of 40 files")
        // The backup is over: WorkManager stops its service, and the last second's notice is still on its way.
        phone.stopped()
        phone.endedDuring("40 of 40 files")
        pass(3_600_000); phone.hand()
        assertEquals("beside \"Backup complete\"", "40 of 40 files", phone.shown)
        // As it is: looked at again once a backup has ended.
        RunningNotices.begin(app, Kind.Backup); phone.hand()
        phone.endedDuring("40 of 40 files")
        RunningNotices.end(app, Kind.Backup)
        pass(2_100); phone.hand()
        assertFalse(phone.up)
        assertNull(phone.shown)
    }

    // ---- And gone -------------------------------------------------------------------------------------------------

    @Test fun theNextBackupSaysWhatItDoesTwentyTimesInARow() = repeat(20) { n ->
        val phone = Phone()
        phone.endedDuring("3 of 40 files")
        val id = run<AsItIs>("1 of 7 files, $n")
        phone.until("run $n shows its own notice") { phone.shown == "1 of 7 files, $n" }
        says.value = "6 of 7 files, $n"
        phone.until("run $n goes on, and so does its notice") { phone.shown == "6 of 7 files, $n" }
        assertEquals("WorkManager is asked once, so Android keeps one notice to hand over again", 1, asked)
        says.value = OVER
        phone.until("run $n ends") { finished(id) }
        pass(20_000); phone.hand()
        assertFalse("nothing holds the service", phone.up)
        assertNull("nothing stays", phone.shown)
    }

    @Test fun whatAnEndedQeftoLeftGoesAsQeftoStarts() {
        val phone = Phone()
        // Qefto starts for the service's sake: Android hands the old notices over after Qefto's own start.
        RunningNotices.start(app)
        phone.hand()
        phone.endedDuring("40 of 40 files")
        assertTrue(phone.up)
        pass(2_100); phone.hand()
        assertFalse(phone.up)
        assertNull(phone.shown)
    }

    @Test fun nothingIsTakenFromABackupThatRuns() {
        RunningNotices.begin(app, Kind.Backup)
        while (shadowOf(app).nextStoppedService != null) Unit
        manager.notify(Kind.Backup.id, notice("1 of 7 files"))
        manager.notify(Kind.Cloud.id, notice("left from before"))
        RunningNotices.clear(app)
        assertNull("the service holds the backup", shadowOf(app).nextStoppedService)
        assertEquals("1 of 7 files", shadowOf(manager).getNotification(Kind.Backup.id).title)
        assertNull("another kind's leftover goes", shadowOf(manager).getNotification(Kind.Cloud.id))
        // Android 11 asks for the notice before the work begins.
        RunningNotices.end(app, Kind.Backup); pass(20_000)
        while (shadowOf(app).nextStoppedService != null) Unit
        RunningNotices.expect(Kind.Backup)
        RunningNotices.clear(app)
        assertNull(shadowOf(app).nextStoppedService)
        pass(61_000)
        RunningNotices.clear(app)
        assertNotNull("what never came is no reason to wait for ever", shadowOf(app).nextStoppedService)
    }

    @Test fun theRealBackupLeavesNothingStanding() {
        val phone = Phone()
        phone.endedDuring("40 of 40 files")
        val id = OneTimeWorkRequestBuilder<CameraBackupWorker>().build().also { WorkManager.getInstance(app).enqueue(it) }.id
        phone.until("the backup ends") { finished(id) }
        pass(20_000); phone.hand()
        assertFalse(phone.up)
        assertNull(phone.shown)
        assertFalse(RunningNotices.going(Kind.Backup))
    }

    /** 3.0.0: the one above has nothing to do and ends at once; with a folder to look at, the whole way is gone. */
    @Test fun aBackupWithAFolderLeavesNothingStandingEither() {
        CameraBackup.save(app, CameraBackup.Settings(folders = listOf(java.io.File(app.filesDir, "Papers").apply { mkdirs() }.path)))
        try {
            val phone = Phone()
            phone.endedDuring("40 of 40 files")
            val id = OneTimeWorkRequestBuilder<CameraBackupWorker>().build().also { WorkManager.getInstance(app).enqueue(it) }.id
            phone.until("the backup ends") { finished(id) }
            pass(20_000); phone.hand()
            assertFalse(phone.up); assertNull(phone.shown); assertFalse(RunningNotices.going(Kind.Backup))
        } finally { CameraBackup.save(app, CameraBackup.Settings()) }
    }

    @Test fun workManagersServiceIsStillCalledThat() {
        assertNotNull(workService)
        val declared = app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_SERVICES).services.orEmpty()
        assertTrue("and Qefto's manifest has it", declared.any { it.name == RunningNotices.WORK_SERVICE })
    }

    // ---- Updates --------------------------------------------------------------------------------------------------

    private val now get() = android.os.SystemClock.elapsedRealtime()

    @Test fun atMostOneASecondAndAlwaysTheLast() {
        val state = MutableStateFlow(0)
        val shown = mutableListOf<Pair<Long, Int>>()
        val job = scope.launch { RunningNotices.follow(Kind.Cloud, state, { state.value }) { shown += now to it } }
        pass(0)
        // Forty changes a second, for five seconds.
        repeat(200) { state.value = it + 1; pass(25) }
        assertTrue("${shown.size}", shown.size in 5..7)
        shown.zipWithNext { a, b -> assertTrue("${b.first - a.first} ms apart", b.first - a.first >= 1_000) }
        pass(1_100)
        assertEquals("the last one is there", 200, shown.last().second)
        val sent = shown.size
        pass(5_000)
        assertEquals("what shows already isn't sent over and over", sent, shown.size)
        pass(10_000)
        assertTrue("but once more now and then, in case Android dropped it", shown.size > sent)
        assertEquals(200, shown.last().second)
        job.cancel()
    }

    @Test fun aRefusedOneIsTriedAgain() {
        val state = MutableStateFlow("1 of 7 files")
        var refuse = true
        var tries = 0
        val shown = mutableListOf<String>()
        val job = scope.launch { RunningNotices.follow(Kind.Backup, state, { state.value }) { tries++; if (refuse) throw IllegalStateException("not allowed now"); shown += it } }
        pass(10_000)
        assertTrue("$tries", tries in 3..5)
        assertTrue(shown.isEmpty())
        state.value = "2 of 7 files"
        refuse = false
        pass(15_100)
        assertEquals("the newest one, once Android allows it", "2 of 7 files", shown.first())
        job.cancel()
    }

    @Test fun afterTelegramsLimitTheNoticeGoesOnTwentyTimesInARow() = repeat(20) { n ->
        cloud.transferState.value = listOf(CloudTransfer("a", "Film.mp4", upload = true, total = 1_000_000_000, done = 100_000_000, state = CloudTransfer.State.Running))
        val service = Robolectric.buildService(CloudService::class.java).create().startCommand(0, 1)
        fun text() = shadowOf(manager).getNotification(Kind.Cloud.id)?.extras?.getString(Notification.EXTRA_TEXT)
        pass(1_100)
        assertEquals("run $n", "100 MB / 1.00 GB", text())
        // Telegram says wait for 30 seconds: nothing moves, and the notice says why.
        TelegramLimits.until.value = System.currentTimeMillis() + 30_000
        pass(1_100)
        assertEquals("run $n", "Telegram is limiting the speed. It goes on by itself.", text())
        pass(28_000)
        TelegramLimits.until.value = 0
        cloud.transferState.value = cloud.transferState.value.map { it.copy(done = 120_000_000) }
        pass(1_100)
        assertEquals("run $n: the next update arrives", "120 MB / 1.00 GB", text())
        cloud.transferState.value = emptyList(); pass(0)
        service.destroy(); pass(20_000)
        assertNull(text())
    }

    @Test fun whileTelegramHoldsItBackTheLineSaysSo() {
        val up = CloudTransfer("a", "Film.mp4", upload = true, total = 1_000_000_000, done = 100_000_000, state = CloudTransfer.State.Running)
        cloudNotice(up, 2, 50_000f, slowed = true).let { assertEquals("Telegram is limiting the speed. It goes on by itself.", it.text); assertEquals("100 MB / 1.00 GB · 2 more", it.sub); assertEquals(10, it.percent) }
        backupNotice(CameraBackup.Pass(2, 40, "Beach.jpg", 40_000_000, 0, 80_000_000), 20_000_000, 50_000f, limited = true)
            .let { assertEquals("Telegram is limiting the speed. It goes on by itself.", it.text); assertEquals("20 MB / 80 MB", it.sub); assertEquals(25, it.percent) }
        TelegramLimits.slowed.value = System.currentTimeMillis()
        assertTrue(TelegramLimits.holds(upload = true)); assertFalse("only uploads are slowed", TelegramLimits.holds(upload = false))
        TelegramLimits.slowed.value = 0; TelegramLimits.until.value = System.currentTimeMillis() + 5_000
        assertTrue("asked to wait, both do", TelegramLimits.holds(upload = false))
    }

    // ---- Android's time limit -------------------------------------------------------------------------------------

    private fun pausedNotice() = shadowOf(manager).getNotification(RunningNotices.PAUSED_ID)

    @Test fun androidsTimeLimitIsSaidAndOpeningQeftoGoesOn() {
        cloud.transferState.value = listOf(CloudTransfer("a", "Film.mp4", upload = true, total = 1_000, done = 10, state = CloudTransfer.State.Running))
        val service = Robolectric.buildService(CloudService::class.java).create().startCommand(0, 1)
        assertTrue(CloudService.running)
        service.get().onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertEquals("Paused by Android", pausedNotice().title)
        assertEquals("Open Qefto to go on.", pausedNotice().extras.getString(Notification.EXTRA_TEXT))
        service.destroy(); pass(20_000)
        assertNull("the running one is gone", shadowOf(manager).getNotification(Kind.Cloud.id))
        assertNotNull("and this one stays", pausedNotice())
        while (shadowOf(app).nextStartedService != null) Unit
        RunningNotices.opened(app)
        assertNull(pausedNotice())
        assertEquals("the upload has its service again", CloudService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
    }

    @Test fun aServiceThatIsOutOfTimeIsToldFromOneThatMayNotStart() {
        val limit = ForegroundServiceStartNotAllowedException("Time limit already exhausted for foreground service type dataSync")
        assertTrue(RunningNotices.outOfTime(limit))
        assertTrue(RunningNotices.outOfTime(java.util.concurrent.ExecutionException(limit)))
        assertFalse(RunningNotices.outOfTime(ForegroundServiceStartNotAllowedException("startForegroundService() not allowed due to mAllowStartForeground false")))
        assertFalse(RunningNotices.outOfTime(IllegalStateException("time limit")))
    }

    @Test fun aDownloadThatRanOutOfTimeWaitsInTheQueue() {
        val store = GrabStore.get(app)
        val job = store.enqueue(DownloadPlan("https://example.com/v", "Long film", "", false, "mp4", 1080, "", "", emptyList(), Destination().forMedia(false)))
        val work = java.io.File(app.cacheDir, "download-${job.id}").apply { mkdirs() }
        java.io.File(work, "film.part").writeText("so far")
        // Android's limit comes as it begins: it stops, and keeps what it has.
        MediaEngine.pause(job.id)
        MediaEngine.download(app, job, store)
        val kept = store.get(job.id)!!
        assertEquals(JobState.QUEUED, kept.state)
        assertEquals("Paused by Android. Open Qefto to go on.", kept.status)
        assertTrue(java.io.File(work, "film.part").isFile)
        assertTrue("it starts again by itself", DownloadScheduler.ready(kept, System.currentTimeMillis(), unmetered = true))
        // Stopped by its own Stop after all: nothing of it stays.
        DownloadService.cancelJob(app, job.id)
        assertNull(store.get(job.id))
        assertFalse(work.exists())
    }
}
