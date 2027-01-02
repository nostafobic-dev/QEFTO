package dev.nostafobic.qefto

import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import dev.nostafobic.qefto.cloud.BackupHolds
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.ChannelMessage
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudBackend
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudIndex
import dev.nostafobic.qefto.cloud.CloudSpace
import dev.nostafobic.qefto.cloud.CloudTransfer
import dev.nostafobic.qefto.cloud.CloudTransferException
import dev.nostafobic.qefto.cloud.Held
import dev.nostafobic.qefto.cloud.PausedUploads
import dev.nostafobic.qefto.cloud.UploadJournals
import dev.nostafobic.qefto.cloud.goOn
import dev.nostafobic.qefto.cloud.lockSafe
import dev.nostafobic.qefto.cloud.openForTest
import dev.nostafobic.qefto.cloud.over
import dev.nostafobic.qefto.cloud.pause
import dev.nostafobic.qefto.cloud.pauseTransfers
import dev.nostafobic.qefto.cloud.removeUploads
import dev.nostafobic.qefto.cloud.resumeUploads
import dev.nostafobic.qefto.cloud.retry
import dev.nostafobic.qefto.cloud.stopOne
import dev.nostafobic.qefto.cloud.tally
import dev.nostafobic.qefto.cloud.uploadFiles
import dev.nostafobic.qefto.files.PhoneFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.Security
import kotlin.random.Random

/**
 * N-456: an upload stopped by hand pauses. It says so at once, keeps the parts that are in the channel for a week, and goes on
 * from them, also after Qefto was closed in between; a folder's backup the same, folder by folder; and Transfers, the ring and
 * the notification say one number.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PauseTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val cloud get() = Cloud.get(context)
    private val key = CloudCrypto.randomKey()
    private val part = 4_096L

    private fun fresh() { Cloud.live().forEach { Cloud.forget(it.accountId) }; CloudAccounts.resetForTest(context) }

    @Before fun before() {
        Security.insertProviderAt(PhoneKeys220(), 1); PhoneKeys220.keys.clear(); PhoneKeys220.rules.clear()
        runCatching { WorkManager.getInstance(context) }.onFailure { WorkManager.initialize(context, Configuration.Builder().build()) }
        fresh(); BackupHolds.reset()
    }

    @After fun after() {
        CameraBackup.save(context, CameraBackup.Settings())
        CameraBackup.goOn(context); CameraBackup.queueState.value = emptyList()
        PhoneFiles.accessCheck = { android.os.Environment.isExternalStorageManager() }
        fresh(); BackupHolds.reset(); Security.removeProvider("AndroidKeyStore")
    }

    /** A Telegram channel in memory. Once [holdAt] files are in, the next one waits at [gate]. */
    private class Channel : CloudBackend {
        override val maxPart: Long = 1L shl 30
        private val ids = java.util.concurrent.atomic.AtomicLong(100)
        val texts = sortedMapOf<Long, String>()
        val documents = sortedMapOf<Long, ByteArray>()
        @Volatile var holdAt = Int.MAX_VALUE
        @Volatile var gate = CompletableDeferred<Unit>()
        @Volatile var waiting = 0
        @Volatile var broken = false
        var sent = 0
        fun size() = synchronized(this) { documents.size }
        override suspend fun sendText(text: String) = ids.incrementAndGet().also { synchronized(this) { texts[it] = text } }
        override suspend fun sendFile(file: File, caption: String?, progress: (Long) -> Unit): Long {
            if (broken) throw CloudTransferException("no")
            progress(file.length() / 2)
            if (size() >= holdAt) { waiting++; try { gate.await() } finally { waiting-- } }
            progress(file.length())
            return ids.incrementAndGet().also { synchronized(this) { sent++; documents[it] = file.readBytes(); caption?.let { c -> texts[it] = c } } }
        }
        override suspend fun messages() = synchronized(this) { (texts.keys + documents.keys).sorted().map { ChannelMessage(it, texts[it], it in documents, 0) } }
        override suspend fun fetch(id: Long, progress: (Long) -> Unit): File = File.createTempFile("qefto-dl", ".bin")
            .apply { writeBytes(synchronized(this@Channel) { documents[id] } ?: throw CloudTransferException("missing")); deleteOnExit() }
        override suspend fun release(id: Long) {}
        override suspend fun delete(ids: List<Long>) { synchronized(this) { ids.forEach { texts.remove(it); documents.remove(it) } } }
        override suspend fun texts(after: Long) = synchronized(this) { texts.filterKeys { it > after }.toList() }
        override suspend fun pinned(): Pair<Long, String>? = null
        override suspend fun pin(id: Long) {}
        fun letThrough() { holdAt = Int.MAX_VALUE; gate.complete(Unit); gate = CompletableDeferred() }
    }

    private fun engine(channel: Channel, safe: Boolean = false) =
        CloudEngine(channel, key, temp.newFolder(), encryptedPart = 1L shl 20, partOf = { _, _ -> part }, safe = safe)

    private fun open(channel: Channel): CloudEngine = engine(channel).also { runBlocking { it.sync() }; cloud.openForTest(it, null, null) }

    /** Qefto was closed and is opened again: nothing it knew is left but what's on the phone. */
    private fun restart(channel: Channel): CloudEngine {
        runBlocking { kotlinx.coroutines.delay(300) }
        fresh(); BackupHolds.reset()
        return open(channel).also { runBlocking { cloud.resumeUploads() } }
    }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!check()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > end) fail("timed out: $what; rows: ${cloud.transfers.value}")
            Thread.sleep(5)
        }
    }

    private fun bytes(n: Int, seed: Int = n) = Random(seed).nextBytes(n)
    private fun file(name: String, size: Int, under: File = temp.root) = File(under.apply { mkdirs() }, name).apply { writeBytes(bytes(size, name.hashCode())) }
    private fun row(name: String) = cloud.transfers.value.firstOrNull { it.name == name }
    private fun state(name: String) = row(name)?.state
    private fun read(engine: CloudEngine, name: String): ByteArray = ByteArrayOutputStream().also { out -> runBlocking { engine.download(engine.index.all().single { it.name == name }, out) } }.toByteArray()

    /** "film.mkv", six parts, [parts] of them in and the next on its way. */
    private fun going(channel: Channel, parts: Int = 3): File {
        val film = file("film.mkv", (part * 5 + 100).toInt())
        channel.holdAt = channel.size() + parts
        cloud.uploadFiles(listOf(film), CloudIndex.ROOT)
        until("part ${parts + 1} is on its way") { channel.waiting == 1 }
        return film
    }

    // ---- One upload --------------------------------------------------------------------------------------------------

    @Test fun aPausedUploadSaysSoAtOnceAndGoesOnFromItsNextPart() {
        val channel = Channel(); val engine = open(channel)
        val film = going(channel)
        val id = row("film.mkv")!!.id
        cloud.pause(listOf(id))
        assertEquals("at once, without waiting for the part on its way", CloudTransfer.State.Paused, state("film.mkv"))
        until("the part on its way ends") { channel.waiting == 0 && row("film.mkv")!!.done == part * 3 }
        assertEquals("the three parts stay in the channel", 3, channel.size())
        val sent = channel.sent
        channel.letThrough()
        assertTrue(cloud.goOn(listOf(id)))
        until("it's in") { state("film.mkv") == CloudTransfer.State.Done }
        assertEquals("the same row all along", id, row("film.mkv")!!.id)
        assertEquals("only the parts that were missing went", 3, channel.sent - sent)
        assertArrayEquals(film.readBytes(), read(engine, "film.mkv"))
        until("nothing is left of the pause") { cloud.paused.all().isEmpty() && File(context.filesDir, "cloud-uploads").listFiles().orEmpty().none { it.extension == "json" } }
    }

    @Test fun pausedAndContinuedTenTimesItIsStillTheSameFile() {
        val channel = Channel(); val engine = open(channel)
        val film = going(channel, parts = 1)
        val id = row("film.mkv")!!.id
        repeat(10) { n ->
            cloud.pause(listOf(id)); assertEquals(CloudTransfer.State.Paused, state("film.mkv"))
            // Sometimes at once, while the part is still ending.
            if (n % 2 == 0) until("it ended") { channel.waiting == 0 }
            cloud.goOn(listOf(id)); assertFalse("it goes, or waits its turn", state("film.mkv") == CloudTransfer.State.Paused)
            until("it sends again") { channel.waiting == 1 && state("film.mkv") == CloudTransfer.State.Running }
        }
        channel.letThrough()
        until("it's in") { state("film.mkv") == CloudTransfer.State.Done }
        assertArrayEquals(film.readBytes(), read(engine, "film.mkv"))
        assertEquals("nothing of the tries is left in the channel", 6, channel.size())
    }

    @Test fun afterARestartItsListedAndGoesOn() {
        val channel = Channel(); open(channel)
        val film = going(channel)
        cloud.pause(listOf(row("film.mkv")!!.id))
        until("it ended") { channel.waiting == 0 && row("film.mkv")!!.done == part * 3 }
        val engine = restart(channel)
        assertEquals("it's there again, and doesn't go on by itself", CloudTransfer.State.Paused, state("film.mkv"))
        assertEquals(part * 3, row("film.mkv")!!.done)
        channel.letThrough(); val sent = channel.sent
        assertTrue(cloud.goOn(listOf(row("film.mkv")!!.id)))
        until("it's in") { state("film.mkv") == CloudTransfer.State.Done }
        assertEquals(3, channel.sent - sent)
        assertArrayEquals(film.readBytes(), read(engine, "film.mkv"))
    }

    @Test fun afterAWeekItAndItsPartsGo() {
        val channel = Channel(); open(channel)
        going(channel)
        cloud.pause(listOf(row("film.mkv")!!.id))
        until("it ended") { channel.waiting == 0 && row("film.mkv")!!.done == part * 3 }
        runBlocking { kotlinx.coroutines.delay(300) }
        // As its list would be, had it been paused eight days ago.
        val list = File(context.filesDir, "${PausedUploads.FOLDER}/${PausedUploads.FILE}")
        val at = cloud.paused.all().single().row.over
        list.writeText(list.readText().replace("$at", "${at - UploadJournals.RETENTION_MS - 86_400_000}"))
        restart(channel)
        assertNull("it's off the list", row("film.mkv"))
        until("and its parts are out of the channel") { channel.size() == 0 }
        assertTrue(cloud.paused.all().isEmpty())
    }

    @Test fun aFileThatIsGoneFailsWithItsReason() {
        val channel = Channel(); open(channel)
        val film = going(channel)
        cloud.pause(listOf(row("film.mkv")!!.id))
        until("it ended") { channel.waiting == 0 && row("film.mkv")!!.done == part * 3 }
        film.delete()
        restart(channel)
        assertEquals(CloudTransfer.State.Failed, state("film.mkv"))
        assertTrue(row("film.mkv")!!.error, row("film.mkv")!!.error.contains("isn't there any more"))
        until("its parts can't be used any more") { channel.size() == 0 }
    }

    @Test fun removingAPausedOneDeletesWhatWasSentAndItsCopy() {
        val channel = Channel(); open(channel)
        val shared = file("shared.bin", (part * 5).toInt(), File(context.filesDir, "${StorageTidy.SHARED}/1"))
        val told = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        channel.holdAt = 2
        cloud.uploadFiles(listOf(shared), CloudIndex.ROOT) { f, ok -> told[f.name] = ok }
        until("it sends") { channel.waiting == 1 }
        val id = row("shared.bin")!!.id
        cloud.pause(listOf(id))
        until("it ended") { channel.waiting == 0 && row("shared.bin")!!.done == part * 2 }
        assertTrue("its copy is needed to go on", shared.exists()); assertTrue(told.isEmpty())
        cloud.removeUploads(listOf(id))
        assertNull("at once", row("shared.bin"))
        until("its parts and its copy go") { channel.size() == 0 && !shared.exists() && told["shared.bin"] == false }
    }

    @Test fun aFailedOneKeepsItsCopyForRetry() {
        val channel = Channel(); val engine = open(channel)
        val shared = file("shared.bin", 3_000, File(context.filesDir, "${StorageTidy.SHARED}/2"))
        val all = shared.readBytes()
        channel.broken = true
        cloud.uploadFiles(listOf(shared), CloudIndex.ROOT)
        until("it failed") { state("shared.bin") == CloudTransfer.State.Failed }
        assertTrue("without it, Retry had nothing to send", shared.exists())
        channel.broken = false
        cloud.retry(listOf(row("shared.bin")!!.id))
        until("it's in") { state("shared.bin") == CloudTransfer.State.Done }
        assertArrayEquals(all, read(engine, "shared.bin"))
        until("and now the copy goes") { !shared.exists() }
    }

    // ---- Several -----------------------------------------------------------------------------------------------------

    @Test fun pausingOneLetsTheNextGoAndAWaitingOneIsPassedOver() {
        val channel = Channel(); open(channel); channel.holdAt = 0
        cloud.uploadFiles(listOf(file("one.bin", 3_000), file("two.bin", 3_100), file("three.bin", 3_200)), CloudIndex.ROOT)
        until("one sends") { channel.waiting == 1 && state("one.bin") == CloudTransfer.State.Running }
        cloud.pause(listOf(row("one.bin")!!.id, row("two.bin")!!.id))
        until("three sends") { channel.waiting == 1 && state("three.bin") == CloudTransfer.State.Running }
        assertEquals(CloudTransfer.State.Paused, state("one.bin")); assertEquals(CloudTransfer.State.Paused, state("two.bin"))
        channel.letThrough()
        until("three is in") { state("three.bin") == CloudTransfer.State.Done }
        cloud.goOn(listOf(row("one.bin")!!.id, row("two.bin")!!.id))
        until("all are in") { cloud.transfers.value.all { it.state == CloudTransfer.State.Done } }
    }

    @Test fun theNotificationsPauseKeepsUploadsAndContinueBringsThemBack() {
        val channel = Channel(); open(channel); channel.holdAt = 0
        cloud.uploadFiles(listOf(file("one.bin", 3_000), file("two.bin", 3_100)), CloudIndex.ROOT)
        until("one sends") { channel.waiting == 1 }
        cloud.pauseTransfers()
        assertTrue(cloud.transfers.value.all { it.state == CloudTransfer.State.Paused })
        RunningNotices.pausedByHand(context, 2, open = false)
        val notices = shadowOf(context.getSystemService(NotificationManager::class.java))
        val notice = notices.getNotification(RunningNotices.PAUSED_UPLOADS_ID)
        assertEquals("2 uploads paused", notice.extras.getString("android.title"))
        assertEquals("Continue", notice.actions.single().title)
        until("both ended") { channel.waiting == 0 }
        channel.letThrough()
        cloud.goOn(cloud.transfers.value.map { it.id })
        until("all are in") { cloud.transfers.value.all { it.state == CloudTransfer.State.Done } }
        until("nothing is paused, so the quiet notice goes") { notices.getNotification(RunningNotices.PAUSED_UPLOADS_ID) == null }
    }

    @Test fun aWaitingOneThatIsStoppedTakesItsEarlierPartsWithIt() {
        val channel = Channel(); open(channel)
        going(channel)
        val film = row("film.mkv")!!.id
        cloud.pause(listOf(film)); until("it ended") { channel.waiting == 0 }
        channel.holdAt = 3
        cloud.uploadFiles(listOf(file("next.bin", 3_000)), CloudIndex.ROOT)
        until("next sends") { channel.waiting == 1 && state("next.bin") == CloudTransfer.State.Running }
        cloud.goOn(listOf(film)); assertEquals(CloudTransfer.State.Waiting, state("film.mkv"))
        cloud.stopOne(film)
        assertNull(row("film.mkv"))
        until("its three parts are out") { channel.size() == 0 }
        channel.letThrough(); until("the other is in") { state("next.bin") == CloudTransfer.State.Done }
    }

    // ---- The Safe ----------------------------------------------------------------------------------------------------

    @Test fun aSafesUploadWaitsUntilItsUnlocked() {
        val main = Channel(); val vault = Channel()
        val kept = CloudCrypto.randomKey()
        fun safe(key: ByteArray) = CloudEngine(vault, key, temp.newFolder(), encryptedPart = 1L shl 20, partOf = { _, _ -> part }, safe = true).also { runBlocking { it.sync() } }
        val first = kept.copyOf()
        cloud.openForTest(engine(main), safe(first), first)
        val secret = file("secret.pdf", (part * 4).toInt())
        vault.holdAt = 2
        cloud.uploadFiles(listOf(secret), CloudIndex.ROOT, CloudSpace.Safe)
        until("it sends") { vault.waiting == 1 }
        val id = row("secret.pdf")!!.id
        cloud.pause(listOf(id)); until("it ended") { vault.waiting == 0 && row("secret.pdf")!!.done == part * 2 }
        cloud.lockSafe()
        assertFalse("locked: it asks for the Safe", cloud.goOn(listOf(id)))
        assertEquals(CloudTransfer.State.Paused, state("secret.pdf"))
        vault.letThrough()
        val again = safe(kept.copyOf())
        cloud.openForTest(cloud.engine, again, kept)
        assertTrue(cloud.goOn(listOf(id)))
        until("it's in") { state("secret.pdf") == CloudTransfer.State.Done }
        assertArrayEquals("readable with the Safe's own key", secret.readBytes(), read(again, "secret.pdf"))
        // And by a Safe opened afresh: the entry was written with the real key, not with one that had been wiped.
        assertEquals(listOf("secret.pdf"), safe(kept.copyOf()).index.all().filter { !it.folder }.map { it.name })
    }

    // ---- The folders' backup -----------------------------------------------------------------------------------------

    private fun folder(name: String, vararg files: Pair<String, Int>) = temp.newFolder(name).also { f -> files.forEach { (n, size) -> file(n, size, f) } }

    @Test fun aPausedFolderWaitsWhileTheOthersGoUpAndThenGoesOn() {
        PhoneFiles.accessCheck = { true }
        val channel = Channel(); val engine = open(channel)
        cloud.phaseState.value = dev.nostafobic.qefto.cloud.CloudPhase.Ready("Ada")
        val big = folder("Big", "a.bin" to (part * 4).toInt(), "b.bin" to 2_000); val small = folder("Small", "c.bin" to 2_500)
        CameraBackup.save(context, CameraBackup.Settings(folders = listOf(big.path, small.path)))
        channel.holdAt = 2
        fun cards() = Transfers.cloudNow(context)
        val card = runBlocking {
            val pass = async(Dispatchers.Default) { CameraBackup.run(context, { false }) }
            until("its third part is on its way") { channel.waiting == 1 }
            assertEquals(setOf("Big", "Small"), cards().map { it.title }.toSet())
            val card = cards().single { it.title == "Big" }
            assertTrue(card.pauses); assertEquals(2, card.legs.single().count); assertTrue("${card.bytes}", card.bytes in part * 4 + 2_000..part * 4 + 2_100) // (a file that has begun counts as it's stored)
            TransferActions.pause(context, listOf(card))
            assertTrue("at once", cards().single { it.title == "Big" }.paused)
            assertFalse(cards().single { it.title == "Small" }.paused)
            channel.letThrough()
            assertEquals("the other folder went up meanwhile", 1, pass.await())
            card.bytes
        }
        assertEquals(listOf("c.bin"), engine.index.all().filter { !it.folder }.map { it.name })
        val held = cards().single { it.title == "Big" }
        assertTrue("it's still listed, with all its files", held.paused); assertEquals(2, held.legs.single().count)
        // A later pass leaves it alone too.
        assertEquals(0, runBlocking { CameraBackup.run(context, { false }) })
        assertTrue(cards().single { it.title == "Big" }.paused)
        // After a restart it's there from what was noted down.
        runBlocking { kotlinx.coroutines.delay(200) }
        fresh(); BackupHolds.reset(); CameraBackup.queueState.value = emptyList()
        val later = open(channel); cloud.phaseState.value = dev.nostafobic.qefto.cloud.CloudPhase.Ready("Ada")
        val asItWas = cards().single()
        assertTrue(asItWas.paused); assertEquals("Big", asItWas.title); assertEquals(card, asItWas.bytes)
        assertEquals("its parts stay in the channel", 2, channel.size() - 1)
        // Continue: it waits its turn until the next pass, which sends only what was missing.
        assertTrue(TransferActions.goOn(context, listOf(asItWas)))
        assertTrue(cards().single().active)
        val sent = channel.sent
        assertEquals(2, runBlocking { CameraBackup.run(context, { false }) })
        assertEquals("three parts of a.bin (encrypted it's a little over four) and b.bin", 4, channel.sent - sent)
        assertArrayEquals(File(big, "a.bin").readBytes(), read(later, "a.bin"))
        assertTrue(BackupHolds.all.value.isEmpty())
    }

    @Test fun pausingEverythingHoldsEveryFolderAndBackUpNowLiftsIt() {
        PhoneFiles.accessCheck = { true }
        val channel = Channel(); open(channel)
        cloud.phaseState.value = dev.nostafobic.qefto.cloud.CloudPhase.Ready("Ada")
        val a = folder("A", "a.bin" to 2_000); val b = folder("B", "b.bin" to 2_100)
        CameraBackup.save(context, CameraBackup.Settings(folders = listOf(a.path, b.path)))
        channel.holdAt = 0
        runBlocking {
            val pass = async(Dispatchers.Default) { CameraBackup.run(context, { false }) }
            until("it sends") { channel.waiting == 1 }
            CameraBackup.pause(context)
            assertEquals(0, pass.await())
        }
        assertEquals(setOf(a.path, b.path), BackupHolds.all.value.keys)
        assertFalse("nothing to look for in the hourly check", CameraBackup.anyOpen(context))
        channel.letThrough()
        CameraBackup.backUpNow(context)
        assertEquals(2, runBlocking { CameraBackup.run(context, { false }) })
    }

    @Test fun aFolderTurnedOffIsForgottenAndOneLeftForAWeekGoesOn() {
        val now = 1_800_000_000_000
        fun held(job: String, at: Long) = Held(job, job, "0", "backup-1-$job", at, 3, 1, 900, 300)
        BackupHolds.hold(context, listOf(held("/a", now), held("/b", now - UploadJournals.RETENTION_MS - 1)))
        BackupHolds.reset()
        assertEquals("kept on the phone", setOf("/a", "/b"), BackupHolds.load(context).keys)
        BackupHolds.releaseOld(context, now)
        assertTrue(BackupHolds.isHeld(context, "/a")); assertFalse(BackupHolds.isHeld(context, "/b"))
        CameraBackup.save(context, CameraBackup.Settings(folders = listOf("/b")))
        assertFalse("/a" in BackupHolds.load(context))
    }

    @Test fun aCardsJobIsToldFromItsBatch() {
        assertEquals("/storage/emulated/0/DCIM-2/Camera", BackupHolds.jobOf("backup-1700000000000-/storage/emulated/0/DCIM-2/Camera"))
        assertEquals(BackupHolds.CAMERA, BackupHolds.jobOf("backup-1700000000000"))
        assertEquals(BackupHolds.APPS, BackupHolds.jobOf("apps-1700000000000"))
        assertNull(BackupHolds.jobOf("")); assertNull(BackupHolds.jobOf("c1"))
    }

    // ---- One number --------------------------------------------------------------------------------------------------

    private fun t(id: String, batch: String, done: Long, total: Long, state: CloudTransfer.State, backup: Boolean = false, title: String = "") =
        CloudTransfer(id, "$id.bin", upload = true, done = done, total = total, state = state, backup = backup, batch = batch, title = title)

    @Test fun theRingSaysWhatTheCardsAddUpTo() {
        val rows = listOf(
            t("a1", "apps-1", 0, 100, CloudTransfer.State.Done, backup = true, title = "Apps"), t("a2", "apps-1", 30, 200, CloudTransfer.State.Running, backup = true, title = "Apps"),
            t("u1", "x", 0, 400, CloudTransfer.State.Done), t("u2", "x", 50, 100, CloudTransfer.State.Waiting),
            // A paused one, and a folder that's through: neither counts while something goes.
            t("p1", "y", 40, 900, CloudTransfer.State.Paused), t("d1", "backup-1-/old", 0, 70, CloudTransfer.State.Done, backup = true, title = "old"),
        )
        // 66 more apps, and a folder, still to start.
        val queue = (3..68).map { CameraBackup.Queued("k$it", "$it.apk", 10, "0", "apps-1", "Apps") } + CameraBackup.Queued("f", "f.jpg", 500, "0", "backup-1-/Camera", "Camera")
        val cards = cloudCards(rows.map { "0" to it }, queue, CardTitles())
        assertEquals("every file of the apps, not the ten that began", 68, cards.single { it.title == "Apps" }.legs.single().count)
        val all = tally(rows.asSequence(), queue, emptyMap())!!
        val pass = CameraBackup.Pass(1, 5, "a2.bin", 200, 0, 1).over(all, 30)
        val jobs = cloudJobs(rows.map { "0" to it }, pass) { null }
        val (done, bytes) = together(cards.filter { it.active })
        assertEquals(100L + 200 + 660 + 500 + 400 + 100, bytes); assertEquals(100L + 30 + 400 + 50, done)
        assertEquals(done.toFloat() / bytes, overallProgress(jobs), 0.0001f)
        assertEquals("69 files go in the backup, one of them is in", 69 to 1, pass.count to pass.index)
    }

    @Test fun whatAPausedCardSays() {
        val size = { n: Long -> "$n B" }
        fun card(vararg rows: CloudTransfer, held: Map<String, Held> = emptyMap(), queue: List<CameraBackup.Queued> = emptyList()) =
            cloudCards(rows.map { "0" to it }, queue, CardTitles(), held = held).single()
        val paused = card(t("a", "x", 300, 400, CloudTransfer.State.Paused), t("b", "x", 0, 600, CloudTransfer.State.Paused))
        assertTrue(paused.paused); assertFalse(paused.active); assertFalse(paused.trouble); assertEquals("with what goes, not under Finished", 1, paused.rank)
        assertEquals(LegWords("Paused · 300 B kept", "30%"), legWords(paused, paused.legs.single(), null, size))
        // One of its files goes again: the card goes.
        assertTrue(card(t("a", "x", 300, 400, CloudTransfer.State.Waiting), t("b", "x", 0, 600, CloudTransfer.State.Paused)).active)
        val waits = card(t("a", "x", 0, 400, CloudTransfer.State.Waiting), t("b", "x", 0, 600, CloudTransfer.State.Waiting))
        assertEquals("Waits its turn · 2 files, 1000 B", legWords(waits, waits.legs.single(), null, size).text)
        // A folder's: with its files still to start, and after a restart from what was noted down.
        val hold = Held("/Camera", "Camera", "0", "backup-1-/Camera", 5, 21, 4, 840, 200)
        val folder = card(t("c", "backup-1-/Camera", 100, 400, CloudTransfer.State.Paused, backup = true, title = "Camera"), held = mapOf(hold.job to hold),
            queue = listOf(CameraBackup.Queued("k", "k.jpg", 100, "0", "backup-1-/Camera", "Camera")))
        assertTrue(folder.paused); assertEquals(2, folder.legs.single().count)
        val later = card(held = mapOf(hold.job to hold))
        assertTrue(later.paused); assertEquals("Camera", later.title); assertEquals(21, later.legs.single().count); assertEquals(840L, later.bytes)
        assertEquals("Paused · 200 B kept", legWords(later, later.legs.single(), null, size).text)
        // Without its note it isn't through either: it was "Finished", with a tick.
        assertTrue(card(t("d", "backup-1-/Old", 100, 400, CloudTransfer.State.Paused, backup = true, title = "Old")).paused)
        assertTrue("it goes on: no Continue once more", card(held = mapOf(hold.job to hold.copy(released = true))).active)
    }

    @Test fun clearLeavesPausedOnesAlone() {
        val channel = Channel(); open(channel)
        going(channel)
        cloud.pause(listOf(row("film.mkv")!!.id)); until("it ended") { channel.waiting == 0 }
        TransferActions.clear(Transfers.cloudNow(context))
        assertNotNull(row("film.mkv"))
        assertEquals(3, channel.size())
    }
}
