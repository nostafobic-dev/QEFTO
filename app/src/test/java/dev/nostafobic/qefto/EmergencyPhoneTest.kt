package dev.nostafobic.qefto

import android.Manifest
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.Keychain
import dev.nostafobic.qefto.phonecopy.Address
import dev.nostafobic.qefto.phonecopy.AppDoor
import dev.nostafobic.qefto.phonecopy.AppFile
import dev.nostafobic.qefto.phonecopy.AppsBack
import dev.nostafobic.qefto.phonecopy.AppsCopy
import dev.nostafobic.qefto.phonecopy.CallsCopy
import dev.nostafobic.qefto.phonecopy.ContactsCopy
import dev.nostafobic.qefto.phonecopy.Drives
import dev.nostafobic.qefto.phonecopy.Emergency
import dev.nostafobic.qefto.phonecopy.EmergencyBook
import dev.nostafobic.qefto.phonecopy.EmergencyContent
import dev.nostafobic.qefto.phonecopy.EmergencyException.Why
import dev.nostafobic.qefto.phonecopy.EmergencyFile
import dev.nostafobic.qefto.phonecopy.EmergencyNotes
import dev.nostafobic.qefto.phonecopy.EmergencyOpen
import dev.nostafobic.qefto.phonecopy.EmergencyPlace
import dev.nostafobic.qefto.phonecopy.FolderShelf
import dev.nostafobic.qefto.phonecopy.PhoneSets
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.Restore
import dev.nostafobic.qefto.phonecopy.RestoreBook
import dev.nostafobic.qefto.phonecopy.Source
import dev.nostafobic.qefto.phonecopy.Stores
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.Tally
import dev.nostafobic.qefto.phonecopy.TreeShelf
import dev.nostafobic.qefto.phonecopy.Where
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.util.Random

/**
 * 3.0.0 (docs/v3/07-emergency-file.md): a whole phone goes into an emergency file, the phone is wiped, and it comes back from the
 * file without any account and without the internet. Against stand-ins for Android's contacts, call log, installer and folder picker.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmergencyPhoneTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var contacts: PhoneBackTest.Rows
    private lateinit var log: SlowRows
    /** Each lot takes as long as on a real phone, or a stop could come only once all of it is in. */
    class SlowRows : PhoneBackTest.Rows() { var wait = 0L; override fun bulkInsert(uri: Uri, values: Array<out ContentValues>): Int { Thread.sleep(wait); return super.bulkInsert(uri, values) } }
    private val storage by lazy { File(context.cacheDir, "phone") }
    private val drive by lazy { File(context.cacheDir, "drive") }
    private val installed = LinkedHashSet<String>()
    private val content = HashMap<String, String>()
    private var finished = 0
    private var online = false
    private val doorBefore = AppsBack.door
    private val before = listOf(Restore.places, Restore.after, Restore.root, Restore.room, Restore.files, Restore.online, EmergencyContent.root, EmergencyContent.files, Emergency.work, Emergency.content, Emergency.lock, EmergencyBook.seal, EmergencyBook.open)
    private val stored = setOf("store.app1", "store.app2")

    @Before fun phone() {
        SwitchBook.resetForTest(context); RestoreBook.resetForTest(context); EmergencyBook.resetForTest(context); AppsCopy.known = emptyMap(); AppsBack.breath = 0; dev.nostafobic.qefto.phonecopy.RestoreWork.shown = true
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)
        contacts = Robolectric.buildContentProvider(PhoneBackTest.Rows::class.java).create(ContactsContract.AUTHORITY).get()
        log = Robolectric.buildContentProvider(SlowRows::class.java).create(CallLog.AUTHORITY).get()
        for (f in listOf(storage, drive)) { f.deleteRecursively(); f.mkdirs() }
        Restore.places = { error("no account may be asked") }; Restore.after = { finished++ }; Restore.root = { storage }; Restore.room = { 1L shl 40 }; Restore.files = { true }; Restore.online = { online }
        EmergencyContent.root = { storage }; EmergencyContent.files = { true }; Emergency.work = {}
        // Android's key store isn't there in a test; the sealing itself has tests of its own (SafeKey220Test).
        EmergencyBook.seal = { _, key -> "sealed " + CloudCrypto.b64(key) }; EmergencyBook.open = { _, s -> CloudCrypto.unb64(s.removePrefix("sealed ")) }
        AppsBack.door = object : AppDoor {
            override fun installed(context: Context, pkg: String) = pkg in installed
            override fun store(context: Context, pkg: String) = pkg == Stores.PLAY
            override fun openStore(context: Context, store: String, pkg: String) = false
            override fun allowed(context: Context) = true
            // Android's own way down, which finds the open file by itself.
            override suspend fun fetch(context: Context, file: AppFile, progress: (Float) -> Unit) = doorBefore.fetch(context, file, progress).also { content[file.pkg] = it.readText() }
            override fun signature(context: Context, file: File, pkg: String) = ""
            override suspend fun install(context: Context, file: File, name: String): String? { installed += name; return null }
        }
    }

    @Suppress("UNCHECKED_CAST") @After fun end() {
        EmergencyOpen.close(context); Emergency.setForTest(null); Restore.setForTest(null); AppsBack.setForTest(null); AppsBack.door = doorBefore; AppsBack.breath = 1_400
        Restore.places = before[0] as suspend (Context) -> List<dev.nostafobic.qefto.phonecopy.Place>; Restore.after = before[1] as (Context) -> Unit; Restore.root = before[2] as () -> File; Restore.room = before[3] as (File) -> Long; Restore.files = before[4] as () -> Boolean; Restore.online = before[5] as (Context) -> Boolean
        EmergencyContent.root = before[6] as () -> File; EmergencyContent.files = before[7] as () -> Boolean; Emergency.work = before[8] as (Context) -> Unit; Emergency.content = before[9] as suspend (Context, dev.nostafobic.qefto.phonecopy.Making) -> List<Source>
        Emergency.lock = before[10] as (Context, String, ByteArray) -> EmergencyFile.Lock?; EmergencyBook.seal = before[11] as (Context, ByteArray) -> String; EmergencyBook.open = before[12] as (Context, String) -> ByteArray?
        SwitchBook.resetForTest(context); RestoreBook.resetForTest(context); EmergencyBook.resetForTest(context)
    }

    // ---- The phone -------------------------------------------------------------------------------------------------------------

    private fun person(name: String, number: String) {
        val raw = contacts.insert(ContactsContract.RawContacts.CONTENT_URI, ContentValues().apply { put("account_type", ""); put("starred", 0) }).lastPathSegment!!.toLong()
        contacts.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply { put("raw_contact_id", raw); put("mimetype", "vnd.android.cursor.item/name"); put("data1", name) })
        contacts.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply { put("raw_contact_id", raw); put("mimetype", "vnd.android.cursor.item/phone_v2"); put("data1", number); put("data2", "2") })
    }
    private fun call(n: Int) { log.insert(CallLog.Calls.CONTENT_URI, ContentValues().apply { put("date", 1_000_000L * n); put("number", "0171${1_000_000 + n}"); put("type", n % 3 + 1); put("duration", n % 90L); put("name", ""); put("presentation", 1); put("features", 0) }) }
    private fun app(pkg: String) {
        val file = File(context.cacheDir, "$pkg.apk").apply { writeBytes("$pkg ".repeat(50).toByteArray()) }
        val pm = shadowOf(context.packageManager)
        pm.installPackage(PackageInfo().apply { packageName = pkg; versionName = "1.0"; longVersionCode = 1; firstInstallTime = 1; applicationInfo = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = pkg; sourceDir = file.path; publicSourceDir = file.path } })
        if (pkg in stored) pm.setInstallSourceInfo(pkg, Stores.PLAY, Stores.PLAY)
        val main = ComponentName(pkg, "$pkg.Main"); pm.addActivityIfNotPresent(main); pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }
    private val whatsapp = "Android/media/com.whatsapp/WhatsApp"
    private val files = (1..30).associate { "DCIM/Camera/IMG_$it.jpg" to 90_000 + it } + mapOf("DCIM/Camera/VID.mp4" to 2_500_000, "Pictures/Screenshots/a.png" to 400, "Documents/letter.pdf" to 900, "Documents/old/tax 2024.pdf" to 1_000, "Download/song.mp3" to 70_000, "loose.txt" to 12,
        "$whatsapp/Databases/msgstore.db.crypt15" to 50_000, "$whatsapp/Media/WhatsApp Images/b.jpg" to 800)
    private fun fill() {
        for (i in 1..60) person("Person $i", "0171${2_000_000 + i}"); for (i in 1..450) call(i); for (i in 1..3) app("made.app$i"); stored.forEach(::app)
        files.forEach { (path, n) -> File(storage, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(n).also { Random(path.hashCode().toLong()).nextBytes(it) }); setLastModified(1_700_000_000_000L + n * 1000L) } }
        // What doesn't belong in: hidden things, and what no app may read.
        for (path in listOf(".thumbnails/x.jpg", "Android/data/some.app/cache", "DCIM/.hidden.jpg")) File(storage, path).apply { parentFile!!.mkdirs(); writeText("no") }
    }
    private fun tree() = storage.walkTopDown().filter { it.isFile }.associate { it.relativeTo(storage).path to it.length().toInt() }
    private fun same() = files.all { (path, n) -> File(storage, path).let { f -> f.length() == n.toLong() && f.lastModified() == 1_700_000_000_000L + n * 1000L && f.readBytes().contentEquals(ByteArray(n).also { Random(path.hashCode().toLong()).nextBytes(it) }) } }
    private fun wipe() {
        contacts.tables.clear(); log.tables.clear(); installed.clear(); content.clear(); storage.deleteRecursively(); storage.mkdirs(); SwitchBook.resetForTest(context); RestoreBook.resetForTest(context)
        EmergencyOpen.close(context)
    }

    private fun begin(everything: Boolean = true, where: Where = Where.Card, target: String = drive.path, lock: String? = null, pass: String = "a long sentence") = runBlocking { Emergency.begin(context, Emergency.Want(everything, where, "My card", target, lock, pass.toCharArray())) }
    private fun run() = runBlocking { withTimeout(60_000) { Emergency.run(context) } }
    private fun make(everything: Boolean = true) = run { fill(); assertTrue(begin(everything)); run(); EmergencyBook.get(context).last!! }
    private fun open(address: Address = Address(Address.DIR, drive.listFiles()!!.first { it.isDirectory }.path), pass: String = "a long sentence"): Pair<String, EmergencyPlace> {
        val found = EmergencyFile.find(address.shelf(context)); val key = found.lock.open(pass.toCharArray())
        val ticket = EmergencyOpen.ticket(context, address, key)
        return ticket to EmergencyPlace(EmergencyFile.open(found, key)).also { EmergencyOpen.hold(ticket, it) }
    }
    private fun bring(o: Pair<String, EmergencyPlace>, without: Set<Piece> = emptySet(), skip: Set<String> = emptySet()) = o.second.phone().let { p -> runBlocking { Restore.begin(context, p, null, Restore.can(p) - without, skip, file = o.first) } }
    private fun restore() = runBlocking { withTimeout(60_000) { Restore.run(context, least = 0) } }

    // ---- There and back -----------------------------------------------------------------------------------------------------------

    @Test fun aWholePhoneComesBackWithoutTheInternet() {
        val made = make()
        assertTrue(made.safe); assertFalse(made.cloud); assertEquals(0, made.missed)
        assertEquals(mapOf(Piece.Contacts to 60, Piece.Calls to 450, Piece.Apps to 5, Piece.Photos to 32, Piece.Folders to 4), made.counts)
        assertEquals("Qefto emergency", drive.list()!!.single().take(15)); assertNull(EmergencyBook.get(context).making); assertNull(Emergency.current.value)
        wipe()
        val o = open()
        val p = o.second.phone()
        assertEquals(made.counts, p.pieces.mapValues { it.value.count }); assertTrue(p.file); assertEquals(setOf("", "Documents", "Download", whatsapp), p.folders.map { it.path }.toSet())
        assertEquals(files.filterKeys { it.startsWith("DCIM") || it.startsWith("Pictures") }.values.sumOf { it.toLong() }, p.photoBytes)
        bring(o)
        assertFalse("its own set isn't begun by this", SwitchBook.get(context).setUp)
        assertTrue(restore()); assertEquals(1, finished)
        assertEquals(60, runBlocking { ContactsCopy.people(context) }.size); assertEquals(450, runBlocking { CallsCopy.calls(context) }.size)
        assertEquals("every file where it was, and nothing else", files, tree()); assertTrue("the same bytes and dates", same())
        assertEquals("also the store's apps: without the internet only their files help", 5, installed.size); assertEquals("made.app1 ".repeat(50), content["made.app1"])
        val done = RestoreBook.get(context).done
        assertEquals(Tally(32, back = 32), done[Piece.Photos]); assertEquals(Tally(6, back = 6), done[Piece.Folders]); assertEquals(Tally(5, back = 5), done[Piece.Apps])
        // Once more: nothing doubles and nothing is written over.
        File(storage, "Documents/letter.pdf").writeText("changed since")
        bring(o); restore()
        assertEquals(60, runBlocking { ContactsCopy.people(context) }.size); assertEquals("changed since", File(storage, "Documents/letter.pdf").readText()); assertEquals(Tally(32, there = 32), RestoreBook.get(context).done[Piece.Photos])
    }

    @Test fun withTheInternetAStoresAppComesFromItsStore() {
        make(); wipe(); online = true
        val o = open(); bring(o, without = setOf(Piece.Photos, Piece.Folders, Piece.Contacts, Piece.Calls)); restore()
        assertEquals("the stand-in's store doesn't open", setOf("made.app1", "made.app2", "made.app3"), installed)
        assertEquals(stored, RestoreBook.get(context).apps.filterValues { it == AppsBack.NO_PAGE }.keys)
    }

    @Test fun smallAndImportantIsJustThat() {
        val made = make(everything = false)
        assertEquals(mapOf(Piece.Contacts to 60, Piece.Calls to 450, Piece.Apps to 5), made.counts)
        val (_, place) = open()
        assertEquals("only the files nobody else has", setOf("made.app1", "made.app2", "made.app3"), PhoneSets.apps(place.index, place.reader.list.card.id).map { it.pkg }.toSet())
    }

    /** Qefto is closed in the middle of every step: only what's written down is known, and it opens the file by itself again. */
    @Test fun aStopOnTheWayBackLosesNothing() {
        make(); wipe(); bring(open()); Restore.room = { Thread.sleep(20); 1L shl 40 }; log.wait = 100
        for ((piece, at) in listOf(Piece.Contacts to 20, Piece.Calls to 100, Piece.Apps to 2, Piece.Photos to 9, Piece.Folders to 2)) {
            runBlocking { withTimeout(60_000) {
                val job = launch(Dispatchers.Default) { Restore.run(context, least = 0) }
                Restore.current.first { it?.piece == piece && it.done >= at }
                job.cancelAndJoin()
            } }
            AppsBack.setForTest(null); Restore.setForTest(null); RestoreBook.forgetForTest(); EmergencyOpen.close(context)
            assertTrue("$piece isn't called done", piece !in RestoreBook.get(context).done)
        }
        restore()
        assertEquals(60, runBlocking { ContactsCopy.people(context) }.size); assertEquals(files, tree()); assertTrue(same()); assertEquals(5, installed.size)
    }

    @Test fun aDriveThatsPulledOutIsWaitedFor() {
        make(); wipe(); bring(open(), without = setOf(Piece.Apps))
        val out = File(context.cacheDir, "pulled")
        runBlocking { withTimeout(60_000) {
            val job = launch(Dispatchers.Default) { Restore.run(context, least = 0) }
            Restore.current.first { it?.piece == Piece.Photos }
            EmergencyOpen.now!!.reader.close(); assertTrue(drive.renameTo(out))
            val held = Restore.current.first { it?.paused == true }
            assertEquals(Emergency.GONE, held!!.why)
            assertTrue(out.renameTo(drive)); Restore.setPaused(false)
            job.join()
        } }
        assertEquals(files, tree()); assertTrue(same())
    }

    @Test fun whatsDamagedIsNamedAndTheRestComesBack() {
        make(); val folder = drive.listFiles()!!.single()
        java.io.RandomAccessFile(File(folder, "qefto-1.qefto"), "rw").use { f -> f.seek(f.length() - 40_000); f.write(ByteArray(8)) }
        wipe(); val o = open(); val health = runBlocking { o.second.reader.check() }
        assertEquals(listOf(1), health.hurt); assertTrue(health.lost.isNotEmpty())
        bring(o); restore()
        val done = RestoreBook.get(context).done
        assertEquals(health.lost.size, done.values.sumOf { it.failed }); assertEquals(files.size - done.filterKeys { it == Piece.Photos || it == Piece.Folders }.values.sumOf { it.failed }, tree().size)
        assertTrue("no half files", tree().keys.none { it.endsWith(".qefto") })
    }

    // ---- Making it --------------------------------------------------------------------------------------------------------------------

    /** Qefto is ended while it writes, and begins again knowing only what's written down. */
    @Test fun itGoesOnAfterAStop() {
        fill(); begin()
        val real = Emergency.content
        // Pieces end where the stop comes: 2 GB is too much for a test, so the stop is between the small and the rest.
        runBlocking { withTimeout(60_000) {
            val job = launch(Dispatchers.Default) { Emergency.run(context) }
            Emergency.current.first { it?.counting == false && it.done > 300_000 }
            job.cancelAndJoin()
        } }
        assertTrue(Emergency.current.value!!.stopped); assertNotNull(EmergencyBook.get(context).making); assertTrue("and it still says how far it got", Emergency.current.value!!.done > 300_000)
        Emergency.setForTest(null); EmergencyBook.forgetForTest(); Emergency.look(context)
        assertTrue("its page says it stands still", Emergency.current.value!!.stopped)
        Emergency.content = real; run()
        assertEquals(files.size, EmergencyBook.get(context).last!!.let { open().second.files.size }); assertEquals(1, drive.list()!!.size)
    }

    @Test fun whatsInTheWayIsSaid() {
        fill(); begin(target = File(context.cacheDir, "no drive").path)
        run(); assertEquals(Why.Gone, Emergency.current.value!!.why); assertNotNull("it can go on once the drive is back", EmergencyBook.get(context).making)
        runBlocking { Emergency.giveUp(context) }; assertNull(EmergencyBook.get(context).making); assertNull(Emergency.current.value)
        File(drive, "my own.txt").writeText("stays")
        begin(); run(); val made = EmergencyBook.get(context).last!!
        begin(); runBlocking { Emergency.giveUp(context) }
        assertEquals("giving up takes only what was begun", setOf("my own.txt", made.name), drive.list()!!.toSet())
        // A second one on the same day gets a name of its own.
        begin(); run(); assertEquals(made.name + " (2)", EmergencyBook.get(context).last!!.name)
    }

    @Test fun onThisPhoneItIsNeverSafe() {
        fill(); begin(where = Where.Phone, target = storage.path); run()
        val made = EmergencyBook.get(context).last!!
        assertFalse(made.safe); assertTrue(File(storage, made.name + "/list.qefto").exists())
        // Another phone's file that's kept here may be its only one: that one goes along.
        File(storage, "Download/Qefto emergency 2026-01-01/list.qefto").apply { parentFile!!.mkdirs(); writeText("another phone's") }
        EmergencyBook.forgetForTest(); EmergencyBook.get(context)
        assertEquals("the folders' backup leaves only its own out", listOf("another phone's"), CameraBackup.walk(storage).filter { "emergency" in it.path.removePrefix(storage.path) }.map { it.readText() })
        assertEquals("and so does the next one", listOf("Download/Qefto emergency 2026-01-01/list.qefto"), runBlocking { EmergencyContent.rest(context, "x") }.map { it.name }.filter { "emergency" in it })
    }

    @Test fun withoutPermissionItTakesWhatItMay() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_CONTACTS); EmergencyContent.files = { false }
        assertEquals(setOf(Piece.Calls, Piece.Apps), make().counts.keys)
    }

    // ---- The lock and the cloud's note ---------------------------------------------------------------------------------------------------

    @Test fun lockedWithTheCloudItOpensWithItsPassphraseAndTheNoteProvesIt() {
        val cloud = Keychain.create("my cloud sentence".toCharArray(), CloudCrypto.Kdf(memoryKiB = 8 * 1024, iterations = 1))
        Emergency.lock = { _, account, key -> if (account == "one") EmergencyFile.cloudLock(cloud.keychain, cloud.masterKey, key) else null }
        fill(); assertFalse("a cloud that isn't there locks nothing", begin(lock = "two")); assertNull(EmergencyBook.get(context).making)
        assertTrue(begin(lock = "one")); run()
        val made = EmergencyBook.get(context).last!!
        assertTrue(made.cloud)
        val (_, place) = open(pass = "my cloud sentence"); val list = place.reader.list; val sha = place.reader.sha
        assertEquals("the hash that was noted is the one on the drive", made.sha, sha)
        val engine = CloudEngine(MemoryChannel(), CloudCrypto.randomKey(), File(context.cacheDir, "up").apply { mkdirs() })
        assertEquals(EmergencyNotes.Match.Unknown, EmergencyNotes.compare(EmergencyNotes.all(engine.index), list, sha).match)
        runBlocking { EmergencyNotes.put(engine, made); EmergencyNotes.put(engine, made) }
        val notes = EmergencyNotes.all(engine.index)
        assertEquals("one note, however often it's sent", 1, notes.size); assertEquals(made.pieces, notes[0].pieces)
        assertTrue("a note isn't a phone", PhoneSets.all(engine.index).isEmpty())
        EmergencyNotes.compare(notes, list, sha).let { assertEquals(EmergencyNotes.Match.Same, it.match); assertEquals(0L, it.newer) }
        assertEquals(EmergencyNotes.Match.Other, EmergencyNotes.compare(notes, list, "another").match)
        runBlocking { EmergencyNotes.put(engine, made.copy(id = "later", at = made.at + 5_000)) }
        assertEquals(made.at + 5_000, EmergencyNotes.compare(EmergencyNotes.all(engine.index), list, sha).newer)
    }

    @Test fun whatsRememberedSurvivesARestart() {
        fill(); begin(); val making = EmergencyBook.get(context)
        assertFalse("no passphrase is kept", "a long sentence" in EmergencyBook.json(making).toString())
        assertEquals(making, EmergencyBook.read(EmergencyBook.json(making).toString())); run()
        val s = EmergencyBook.get(context); assertEquals(s, EmergencyBook.read(EmergencyBook.json(s).toString())); assertEquals(1, s.notes.size)
    }

    // ---- For another device -----------------------------------------------------------------------------------------------------------------

    @Test fun forAnotherDeviceItIsOneFileThatGoesOnceItArrived() {
        fill(); begin(where = Where.Device, target = ""); run()
        val made = EmergencyBook.get(context).last!!; val zip = Emergency.zip(context)!!
        assertFalse("not before it has arrived", made.safe); assertEquals(made.name + ".zip", zip.name); assertFalse("nobody is in the hub", Emergency.send(context, "x"))
        val there = File(context.cacheDir, "received.zip"); zip.copyTo(there, overwrite = true)
        Emergency.arrived(context, "Galaxy Tab")
        assertTrue(EmergencyBook.get(context).last!!.safe); assertEquals("Galaxy Tab", EmergencyBook.get(context).last!!.place); assertNull(Emergency.zip(context)); assertFalse(zip.exists())
        wipe(); val o = open(Address(Address.ZIP, there.path)); assertTrue(runBlocking { o.second.reader.check() }.whole)
        bring(o); restore(); assertEquals(files, tree()); assertTrue(same())
    }

    /** Over this phone's own hub: a no keeps it waiting, a yes counts only once it's collected there, and then the one here goes. */
    @Test fun throughTheHubItCountsOnceItsCollected() {
        val access = HubAccess { 1_000_000L }; val library = HubLibrary(File(context.cacheDir, "hub").apply { mkdirs() }, access) { 1_000_000L }
        val tablet = access.session(access.pair("Galaxy Tab", access.issue("pair").code, "10.0.0.2", app = true))
        suspend fun offered() = withTimeout(20_000) { var o: FileOffer? = null; while (o == null) { o = library.waitingFor(tablet.id).firstOrNull(); kotlinx.coroutines.delay(20) }; o }
        try { runBlocking {
            Sharing.hosting(HostRoom(access, library)); withTimeout(20_000) { Sharing.devices.first { all -> all.any { it.id == tablet.id } } }
            fill(); Emergency.begin(context, Emergency.Want(false, Where.Device, "Galaxy Tab", "", null, "a long sentence".toCharArray(), Sharing.devices.value.first { it.id == tablet.id })); withTimeout(60_000) { Emergency.run(context) }
            // It goes by itself once it's made.
            val first = offered(); val zip = Emergency.zip(context)!!
            assertEquals(zip.name, first.name); assertEquals(zip.length(), first.size); assertNotNull(Emergency.sending.value)
            library.decline(first.id, tablet.id)
            withTimeout(20_000) { Emergency.sending.first { it == null } }
            assertFalse("a no isn't arrived", EmergencyBook.get(context).last!!.arrived); assertTrue(zip.exists())
            assertTrue(Emergency.send(context, tablet.id))
            val second = offered(); library.accept(second.id, tablet.id)
            kotlinx.coroutines.delay(300); assertFalse("nor is a yes", EmergencyBook.get(context).last!!.safe)
            library.collected(second.id, tablet.id)
            withTimeout(20_000) { EmergencyBook.state(context).first { it.last!!.arrived } }
            assertEquals("Galaxy Tab", EmergencyBook.get(context).last!!.place); withTimeout(20_000) { while (zip.exists()) kotlinx.coroutines.delay(20) }
        } } finally { Sharing.hosting(null); Sharing.reset() }
    }

    // ---- Through Android's folder picker: a USB drive -------------------------------------------------------------------------------------------

    /**
     * A drive as Android hands it out: documents with ids, no paths. A plain provider that answers as Android's own does, because
     * the test's Android asks a DocumentsProvider in a way that real ones refuse since Android 8.
     */
    class Picked : ContentProvider() {
        companion object { var top: File? = null; var out = false }
        private fun file(id: String) = File(top!!, id.removePrefix("top").removePrefix("/"))
        private fun id(f: File) = if (f == top) "top" else "top/" + f.relativeTo(top!!).path
        private fun there() { if (out) throw IllegalStateException("no drive") }
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = 0
        override fun query(uri: Uri, projection: Array<out String>?, where: String?, args: Array<out String>?, order: String?): Cursor {
            there()
            return MatrixCursor(projection!!).also { c -> file(DocumentsContract.getDocumentId(uri)).listFiles().orEmpty().forEach { f ->
                c.newRow().add(Document.COLUMN_DOCUMENT_ID, id(f)).add(Document.COLUMN_DISPLAY_NAME, f.name).add(Document.COLUMN_MIME_TYPE, if (f.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream")
            } }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor { if (out) throw FileNotFoundException("no drive"); return ParcelFileDescriptor.open(file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode)) }
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            there()
            @Suppress("DEPRECATION") val uri = extras!!.getParcelable<Uri>("uri")!!
            val at = file(DocumentsContract.getDocumentId(uri))
            return Bundle().apply { when (method) {
                "android:createDocument" -> { val f = File(at, extras.getString(Document.COLUMN_DISPLAY_NAME)!!); if (extras.getString(Document.COLUMN_MIME_TYPE) == Document.MIME_TYPE_DIR) f.mkdirs() else f.createNewFile(); putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, id(f))) }
                "android:deleteDocument" -> at.deleteRecursively()
                else -> error(method)
            } }
        }
    }

    private fun plugIn(): Uri {
        Picked.top = drive; Picked.out = false
        Robolectric.buildContentProvider(Picked::class.java).create("test.drive")
        return DocumentsContract.buildTreeDocumentUri("test.drive", "top")
    }

    @Test fun aUsbDriveIsWrittenAndReadThroughThePicker() {
        val tree = plugIn()
        assertTrue(TreeShelf(context, tree, "").works()); assertTrue("the try leaves nothing", drive.list()!!.isEmpty())
        fill(); begin(where = Where.Usb, target = tree.toString()); run()
        assertNull(Emergency.current.value?.why); val made = EmergencyBook.get(context).last!!
        assertTrue(made.safe)
        assertEquals(setOf("READ ME.txt", "list.qefto", "list-copy.qefto", "qefto-1.qefto"), File(drive, made.name).list()!!.toSet())
        wipe()
        val (name, shelf) = Drives.finds(context, tree).single(); assertEquals(made.name, name); assertTrue(shelf.names().contains("list.qefto"))
        val o = open(Address(Address.TREE, tree.toString(), name)); assertTrue(runBlocking { o.second.reader.check() }.whole)
        bring(o); restore(); assertEquals(files, tree()); assertTrue(same())
        assertEquals("picked itself, it's found too", "", Drives.finds(context, DocumentsContract.buildTreeDocumentUri("test.drive", "top/$name")).single().first)
    }

    @Test fun aUsbDriveThatsPulledOutSaysSoAndGoesOn() {
        val tree = plugIn(); fill(); begin(where = Where.Usb, target = tree.toString())
        Picked.out = true; run(); assertEquals(Why.Gone, Emergency.current.value!!.why)
        Picked.out = false; run(); assertTrue(EmergencyBook.get(context).last!!.safe); assertTrue(FolderShelf(File(drive, EmergencyBook.get(context).last!!.name)).names().size >= 4)
        Picked.out = true; assertFalse(TreeShelf(context, tree, "").works()); assertTrue(runCatching { Drives.finds(context, tree) }.isFailure)
    }

    /** A place on the phone, or one another app lends, never passes for a drive, whatever was asked for. */
    @Test fun whereAPickedPlaceReallyIs() {
        fun at(id: String) = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
        assertEquals(Where.Phone, Drives.of(context, at("primary:Backups"), Where.Usb).first); assertEquals(Where.Phone, Drives.of(context, at("home:"), Where.Card).first)
        assertEquals("one Android doesn't know", Where.Else, Drives.of(context, at("1234-ABCD:"), Where.Usb).first)
        assertEquals(Where.Else, Drives.of(context, plugIn(), Where.Usb).first)
        assertFalse(Where.Else.away); assertFalse(Where.Phone.away)
    }
}
