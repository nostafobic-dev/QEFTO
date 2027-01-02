package dev.nostafobic.qefto

import android.Manifest
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.provider.CallLog
import android.provider.ContactsContract
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudIndex
import dev.nostafobic.qefto.cloud.CloudSource
import dev.nostafobic.qefto.phonecopy.AppDoor
import dev.nostafobic.qefto.phonecopy.AppFile
import dev.nostafobic.qefto.phonecopy.AppFiles
import dev.nostafobic.qefto.phonecopy.AppsBack
import dev.nostafobic.qefto.phonecopy.AppsCopy
import dev.nostafobic.qefto.phonecopy.CallsCopy
import dev.nostafobic.qefto.phonecopy.ContactsCopy
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.OldPhones
import dev.nostafobic.qefto.phonecopy.PhoneCopy
import dev.nostafobic.qefto.phonecopy.PhoneSets
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.PieceFacts
import dev.nostafobic.qefto.phonecopy.Place
import dev.nostafobic.qefto.phonecopy.Restore
import dev.nostafobic.qefto.phonecopy.RestoreBook
import dev.nostafobic.qefto.phonecopy.Standing
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.Tally
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

/**
 * 3.0.0 (docs/v3/06-restore.md › Done when): a phone's set is brought back on a clean phone, stopped in the middle of each step,
 * and finishes without doubles. Against channels in memory and stand-ins for Android's contacts, call log and installer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private class Account(val name: String, context: Context, n: Int) { val channel = MemoryChannel(); val engine = CloudEngine(channel, CloudCrypto.randomKey(), File(context.cacheDir, "up$n").apply { mkdirs() }) }
    private val first by lazy { Account("@first", context, 1) }
    private val second by lazy { Account("@second", context, 2) }
    private var signedIn = listOf<Account>()
    private lateinit var contacts: PhoneBackTest.Rows
    private lateinit var log: PhoneBackTest.Rows
    private lateinit var storage: File
    private val installed = LinkedHashSet<String>()
    private val asked = ArrayList<String>()
    private var answer: suspend (String) -> String? = { null }
    private var finished = 0
    private val doorBefore = AppsBack.door
    private val placesBefore = Restore.places; private val afterBefore = Restore.after; private val rootBefore = Restore.root; private val roomBefore = Restore.room; private val filesBefore = Restore.files

    @Before fun phone() {
        SwitchBook.resetForTest(context); RestoreBook.resetForTest(context); AppsCopy.known = emptyMap(); AppsBack.breath = 0; AppFiles.forgetAsked(); dev.nostafobic.qefto.phonecopy.RestoreWork.shown = true
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)
        contacts = Robolectric.buildContentProvider(PhoneBackTest.Rows::class.java).create(ContactsContract.AUTHORITY).get()
        log = Robolectric.buildContentProvider(PhoneBackTest.Rows::class.java).create(CallLog.AUTHORITY).get()
        storage = File(context.cacheDir, "storage").apply { deleteRecursively(); mkdirs() }
        signedIn = listOf(first)
        Restore.places = { signedIn.map { Place(it.name, it.engine.index, it.engine.takeIf { _ -> !it.channel.away }, it.name) } }
        Restore.after = { finished++ }; Restore.root = { storage }; Restore.room = { 1L shl 40 }; Restore.files = { true }
        AppsBack.door = object : AppDoor {
            override fun installed(context: Context, pkg: String) = pkg in installed
            override fun store(context: Context, pkg: String) = false
            override fun openStore(context: Context, store: String, pkg: String) = false
            override fun allowed(context: Context) = true
            override suspend fun fetch(context: Context, file: AppFile, progress: (Float) -> Unit) = File(context.cacheDir, "back-${file.pkg}").apply { outputStream().use { first.engine.download(file.node, it) } }
            override fun signature(context: Context, file: File, pkg: String) = ""
            override suspend fun install(context: Context, file: File, name: String): String? { asked += name; return answer(name).also { if (it == null) installed += file.name.removePrefix("back-") } }
        }
    }

    @After fun end() {
        Restore.setForTest(null); AppsBack.setForTest(null); AppsBack.door = doorBefore; AppsBack.breath = 1_400
        Restore.places = placesBefore; Restore.after = afterBefore; Restore.root = rootBefore; Restore.room = roomBefore; Restore.files = filesBefore
        SwitchBook.resetForTest(context); RestoreBook.resetForTest(context)
    }

    // ---- The old phone --------------------------------------------------------------------------------------------------------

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
        val main = ComponentName(pkg, "$pkg.Main"); pm.addActivityIfNotPresent(main); pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }
    private val whatsapp = "Android/media/com.whatsapp/WhatsApp"
    private fun file(to: Account, folder: String, inside: String, text: String, at: Long = 1_700_000_000_000L, mime: String = "application/pdf") = runBlocking {
        val bytes = text.toByteArray()
        to.engine.upload(CloudSource(inside.substringAfterLast('/'), bytes.size.toLong(), mime, at, { bytes.inputStream() }, source = "dir:${folder.substringAfterLast('/')}/$inside:${bytes.size}:$at"), CloudIndex.ROOT)
    }

    /** 300 contacts, 500 calls, 8 apps, and three folders; then the phone is gone and a clean one is in the hand. */
    private fun oldPhone(people: Int = 300, calls: Int = 500): String = runBlocking {
        for (i in 1..people) person("Person $i", "0171${2_000_000 + i}"); for (i in 1..calls) call(i); for (i in 1..8) app("made.app$i")
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls, CopyKind.Apps))
        PhoneCopy.copy(context, first.engine, all = true)
        val id = SwitchBook.get(context).id
        for (stores in listOf(false, true)) AppFiles.send(context, first.engine, { PhoneSets.apps(first.engine.index, id) }, stores) { source, parent, _ -> first.engine.upload(source, parent) }
        for (i in 1..6) file(first, "Documents", "paper $i.pdf", "paper $i"); file(first, "Documents", "old/letter.txt", "first", at = 1_600_000_000_000L); file(first, "Documents", "old/letter.txt", "second version", at = 1_650_000_000_000L)
        for (i in 1..4) file(first, "DCIM/Camera", "IMG_$i.jpg", "photo $i", mime = "image/jpeg")
        file(first, whatsapp, "Databases/msgstore.db.crypt15", "chats"); file(first, whatsapp, "Media/WhatsApp Images/a.jpg", "a picture", mime = "image/jpeg")
        file(first, "Somebody else's", "theirs.txt", "not this phone's")
        PhoneSets.describe(first.engine, PhoneSets.of(first.engine.index, id)!!, PhoneCopy.card(SwitchBook.get(context), folders = listOf("DCIM/Camera", "Documents", whatsapp)), System.currentTimeMillis())
        clean()
        id
    }
    private fun clean() {
        contacts.tables.clear(); log.tables.clear(); installed.clear(); asked.clear(); storage.deleteRecursively(); storage.mkdirs()
        SwitchBook.resetForTest(context); RestoreBook.resetForTest(context)
    }
    private fun look(id: String) = runBlocking { OldPhones.look(Restore.places(context)).first { it.id == id } }
    private fun begin(id: String, same: Boolean? = false, without: Set<Piece> = emptySet(), skip: Set<String> = emptySet()) = look(id).let { p -> runBlocking { Restore.begin(context, p, same, Restore.can(p) - without, skip) } }
    private fun run() = runBlocking { withTimeout(60_000) { Restore.run(context, least = 0) } }
    private fun people() = runBlocking { ContactsCopy.people(context) }
    private fun calls() = runBlocking { CallsCopy.calls(context) }
    private fun tree() = storage.walkTopDown().filter { it.isFile }.map { it.relativeTo(storage).path }.toSortedSet().toList()
    private val whole = listOf("$whatsapp/Databases/msgstore.db.crypt15", "$whatsapp/Media/WhatsApp Images/a.jpg") + listOf("Documents/old/letter.txt") + (1..6).map { "Documents/paper $it.pdf" }

    @Test fun aNewPhoneSeesWhatTheOldOneHad() {
        val id = oldPhone()
        val p = look(id)
        assertEquals(mapOf(Piece.Contacts to 300, Piece.Calls to 500, Piece.Apps to 8, Piece.Photos to 5, Piece.Folders to 3), p.pieces.mapValues { it.value.count })
        assertEquals("only what comes down counts", mapOf("DCIM/Camera" to 0, "Documents" to 7, whatsapp to 2), p.folders.associate { it.path to it.files })
        assertTrue(p.missing.isEmpty()); assertFalse(p.newer); assertFalse(Piece.Messages in Restore.can(p))
    }

    @Test fun aWholePhoneComesBack() {
        val id = oldPhone()
        begin(id)
        val own = SwitchBook.get(context)
        assertNotEquals("another phone starts a set of its own", id, own.id); assertTrue(own.setUp)
        assertTrue(run()); assertEquals(1, finished)
        assertEquals(300, people().size); assertEquals(500, calls().size); assertEquals(8, installed.size)
        assertEquals("photos stay in the cloud, WhatsApp's folder is whole", whole.sorted(), tree())
        assertEquals("the newest version", "second version", File(storage, "Documents/old/letter.txt").readText()); assertEquals(1_650_000_000_000L, File(storage, "Documents/old/letter.txt").lastModified())
        assertTrue("its backup knows the file again", first.engine.index.sources().contains(dev.nostafobic.qefto.cloud.CameraBackup.folderKey(File(storage, "Documents"), File(storage, "Documents/paper 1.pdf"))))
        val done = RestoreBook.get(context).done
        assertEquals(Tally(300, back = 300), done[Piece.Contacts]); assertEquals(Tally(8, back = 8), done[Piece.Apps]); assertEquals(Tally(9, back = 9), done[Piece.Folders])
        assertEquals("the old set is as it was", 300 to 8, look(id).pieces.getValue(Piece.Contacts).count to PhoneSets.apps(first.engine.index, id).size)
        // And once more: nothing doubles.
        begin(id, same = null); run()
        assertEquals(300, people().size); assertEquals(500, calls().size); assertEquals(8, asked.size); assertEquals(whole.sorted(), tree())
        assertEquals(Tally(300, there = 300), RestoreBook.get(context).done[Piece.Contacts]); assertEquals(Tally(9, there = 9), RestoreBook.get(context).done[Piece.Folders])
    }

    /** The app is closed in the middle of every step, and everything Qefto knew but what's written down is gone. */
    @Test fun aStopInTheMiddleOfEachStepLosesAndDoublesNothing() {
        val id = oldPhone()
        begin(id)
        for ((piece, at) in listOf(Piece.Contacts to 120, Piece.Calls to 200, Piece.Apps to 3, Piece.Folders to 4)) {
            runBlocking { withTimeout(60_000) {
                val job = launch(Dispatchers.Default) { Restore.run(context, least = 0) }
                Restore.current.first { it?.piece == piece && it.done >= at }
                job.cancelAndJoin()
            } }
            AppsBack.setForTest(null); Restore.setForTest(null); RestoreBook.forgetForTest()
            assertTrue("$piece isn't called done", piece !in RestoreBook.get(context).done); assertTrue(RestoreBook.get(context).going)
            assertTrue("no half files", storage.walkTopDown().none { it.name.endsWith(".qefto") })
        }
        run()
        assertEquals(300, people().size); assertEquals(300, people().map { it.name }.toSet().size); assertEquals(500, calls().size); assertEquals(whole.sorted(), tree())
        assertEquals("nobody was asked twice about an app that's here", 8, installed.size); assertTrue("at most the one on its way again", asked.size <= 9)
        assertEquals(1, finished)
    }

    @Test fun aPauseHoldsItWhereItIs() {
        val id = oldPhone(people = 200, calls = 10)
        begin(id, without = setOf(Piece.Apps, Piece.Folders))
        runBlocking { withTimeout(60_000) {
            val job = launch(Dispatchers.Default) { Restore.run(context, least = 0) }
            Restore.current.first { it?.piece == Piece.Contacts && it.done >= 50 }; Restore.pause()
            kotlinx.coroutines.delay(300); val n = people().size
            assertTrue("$n", n in 50..199); kotlinx.coroutines.delay(200); assertEquals("it stands still", n, people().size)
            // The button, without the app's own scope: the run is this test's.
            AppsBack.goOn(); Restore.setPaused(false)
            job.join()
        } }
        assertEquals(200, people().size); assertEquals(200, people().map { it.name }.toSet().size)
        assertNull("left out: not done, and not missing", RestoreBook.get(context).done[Piece.Folders])
    }

    /** After a reset it's the same phone with nothing on it: it goes on with its old set, and copies nothing until it's filled again. */
    @Test fun theSamePhoneGoesOnWithItsOldSet() {
        val id = oldPhone(people = 20, calls = 20)
        assertFalse("nothing goes up before the question is answered", PhoneCopy.active(context))
        val now = System.currentTimeMillis()
        begin(id, same = true)
        val s = SwitchBook.get(context)
        assertEquals(id, s.id); assertEquals(setOf(CopyKind.Contacts, CopyKind.Calls, CopyKind.Apps), s.on); assertEquals(20, s.kinds.getValue(CopyKind.Contacts).count); assertEquals("@first", s.account)
        assertEquals("its days begin today", 1, SwitchBook.week(s).size)
        assertTrue(Restore.holds(context)); assertFalse("not while it's half full", PhoneCopy.anythingDue(context)); assertNull(runBlocking { PhoneCopy.run(context, all = true) })
        assertFalse("but not for ever, if nobody comes back to it", Restore.holds(context, now + 26 * 3_600_000L))
        run()
        assertFalse(Restore.holds(context))
        runBlocking { PhoneCopy.copy(context, first.engine, all = true) }
        assertEquals("a second copy in the same set", 2, PhoneSets.copies(first.engine.index, id, CopyKind.Contacts).size); assertEquals(1, PhoneSets.all(first.engine.index).size)
    }

    /** The phone's copies are in one account, its photos and folders in the other. */
    @Test fun aPartInAnotherAccountIsNamedAndComesLater() {
        val id = oldPhone(people = 10, calls = 10)
        val card = PhoneCopy.card(SwitchBook.get(context).copy(id = id, label = "Old phone", created = 1), with = listOf("@second"), folders = listOf("Documents", "DCIM/Camera"), where = mapOf("contacts" to listOf("@second"), "calls" to listOf("@first", "@second"), "photos" to listOf("@second"), "folders" to listOf("@second")))
        val set = runBlocking { PhoneSets.open(second.engine, card) }
        runBlocking {
            PhoneSets.describe(first.engine, PhoneSets.of(first.engine.index, id)!!, card, System.currentTimeMillis())
            // Its contacts are only in the second, and so is the younger half of its calls.
            for (c in PhoneSets.copies(first.engine.index, id, CopyKind.Contacts)) { PhoneSets.put(second.engine, set, CopyKind.Contacts, c.at, 10, PhoneSets.read(first.engine, c.node)); first.engine.delete(c.node.id) }
            PhoneSets.put(second.engine, set, CopyKind.Calls, System.currentTimeMillis() + 5, 15, dev.nostafobic.qefto.phonecopy.CallsFile.pack((11..15).map { dev.nostafobic.qefto.phonecopy.Call(1_000_000L * it, "0199$it", 1, 5) }))
            first.engine.index.all().filter { it.source?.startsWith("dir:") == true }.forEach { first.engine.delete(it.id) }
        }
        file(second, "Documents", "theirs.pdf", "in the second")
        val p = look(id)
        assertEquals(listOf("@second"), p.missing)
        assertEquals("what won't come without it", setOf(Piece.Contacts, Piece.Photos, Piece.Folders), p.pieces.filterValues { it.where == "@second" }.keys)
        assertEquals(setOf(Piece.Calls, Piece.Apps), Restore.can(p))
        begin(id); run()
        assertEquals(0, people().size); assertEquals(10, calls().size); assertEquals("@second", RestoreBook.get(context).where[Piece.Contacts])
        // Signed in to the other one too.
        signedIn = listOf(first, second)
        assertTrue(look(id).missing.isEmpty()); begin(id, same = null); run()
        assertEquals(10, people().size); assertEquals("both halves of the history", 15, calls().size); assertEquals(listOf("Documents/theirs.pdf"), tree())
        // Its name isn't known yet, or is another one by now: it holds the phone's set, so it's here.
        assertTrue(runBlocking { OldPhones.one(listOf(Place("@first", first.engine.index, first.engine), Place("another account", second.engine.index, second.engine)), id) }.let { it.missing.isEmpty() && it.pieces.values.all { c -> c.here } })
        // Signed in to the other one alone, the phone is known there too, with what that one has.
        runBlocking { OldPhones.one(listOf(Place("@second", second.engine.index, second.engine)), id) }.let { assertTrue(it.has(Piece.Contacts) && it.has(Piece.Folders)); assertFalse(it.has(Piece.Apps)) }
        // One of them can't be reached: it waits instead of bringing half.
        clean(); second.channel.away = true; begin(id)
        runBlocking { withTimeout(60_000) {
            val job = launch(Dispatchers.Default) { Restore.run(context, least = 0) }
            assertEquals(Restore.AWAY, Restore.current.first { it?.paused == true }!!.why); assertEquals(0, people().size)
            second.channel.away = false; Restore.setPaused(false); job.join()
        } }
        assertEquals(10, people().size)
    }

    @Test fun whatIsThereStaysAndNothingIsWrittenOutside() {
        val id = oldPhone(people = 1, calls = 1)
        File(storage, "Documents").mkdirs(); File(storage, "Documents/paper 1.pdf").writeText("mine, newer")
        // A key that leads out of its folder, as a changed cloud could say.
        runBlocking { first.engine.upload(CloudSource("x", 3, "text/plain", 1, { "bad".byteInputStream() }, source = "dir:Documents/../../escaped.txt:3:1"), CloudIndex.ROOT) }
        begin(id, without = setOf(Piece.Apps), skip = setOf(whatsapp)); run()
        assertEquals("mine, newer", File(storage, "Documents/paper 1.pdf").readText())
        assertFalse(File(storage.parentFile, "escaped.txt").exists()); assertFalse(File(storage, "escaped.txt").exists())
        assertEquals(Tally(8, back = 6, there = 1, failed = 1), RestoreBook.get(context).done[Piece.Folders]); assertTrue("left out", tree().none { it.startsWith("Android") })
    }

    @Test fun aFullPhoneADamagedCopyAndANo() {
        val id = oldPhone(people = 5, calls = 5)
        // A newer copy of the contacts that's damaged: the one before it is used.
        runBlocking { val set = PhoneSets.of(first.engine.index, id)!!
            val bad = PhoneSets.put(first.engine, set, CopyKind.Contacts, System.currentTimeMillis() + 9_000, 5, ByteArray(40)); assertEquals(bad.node.id, PhoneSets.copies(first.engine.index, id, CopyKind.Contacts)[0].node.id) }
        Restore.room = { 10 }
        begin(id, without = setOf(Piece.Apps))
        // Android says no to the calls.
        Robolectric.buildContentProvider(Refusing::class.java).create(CallLog.AUTHORITY)
        runBlocking { withTimeout(60_000) {
            val job = launch(Dispatchers.Default) { Restore.run(context, least = 0) }
            assertEquals("counted before each file", Restore.FULL, Restore.current.first { it?.paused == true }!!.why)
            assertEquals(5, people().size); assertEquals(Tally(5, failed = 5, why = Restore.NO), RestoreBook.get(context).done[Piece.Calls]); assertTrue(tree().isEmpty())
            Restore.room = { 1L shl 40 }; Restore.setPaused(false); job.join()
        } }
        assertEquals(whole.sorted(), tree())
    }
    class Refusing : android.content.ContentProvider() {
        private fun no(): Nothing = throw SecurityException("no")
        override fun onCreate() = true
        override fun getType(uri: android.net.Uri): String? = null
        override fun insert(uri: android.net.Uri, values: ContentValues?) = no()
        override fun delete(uri: android.net.Uri, s: String?, a: Array<String>?) = no()
        override fun update(uri: android.net.Uri, v: ContentValues?, s: String?, a: Array<String>?) = no()
        override fun query(uri: android.net.Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = no()
    }

    @Test fun aListOfAppsThatCantBeReadIsALoss() {
        val id = oldPhone(people = 1, calls = 1)
        runBlocking { val set = PhoneSets.of(first.engine.index, id)!!; PhoneSets.copies(first.engine.index, id, CopyKind.Apps).forEach { first.engine.delete(it.node.id) }; PhoneSets.put(first.engine, set, CopyKind.Apps, 5, 8, ByteArray(40)) }
        begin(id); run()
        assertEquals(Tally(8, failed = 8, why = Restore.DAMAGED), RestoreBook.get(context).done[Piece.Apps]); assertEquals("the rest came", 1, people().size)
    }

    @Test fun theAppsCanWaitAndTheFoldersDont() {
        val id = oldPhone(people = 1, calls = 1)
        answer = { if (it == "made.app3") kotlinx.coroutines.awaitCancellation() else if (it == "made.app2") "Install cancelled." else null }
        begin(id)
        runBlocking { withTimeout(60_000) {
            val job = launch(Dispatchers.Default) { Restore.run(context, least = 0) }
            AppsBack.current.first { it?.one?.entry?.pkg == "made.app3" && it.one?.at == AppsBack.At.Asking }
            Restore.leaveApps(); job.join()
        } }
        assertEquals("the rest later", Tally(8, back = 1, failed = 7), RestoreBook.get(context).done[Piece.Apps]); assertEquals(whole.sorted(), tree())
        // What isn't here is asked of the phone itself; offline nothing is known, and that isn't "all here".
        assertEquals(7, runBlocking { dev.nostafobic.qefto.phonecopy.notHere(context, RestoreBook.get(context)) }!!.size)
        first.channel.away = true; Restore.setForTest(null)
        assertNull(runBlocking { dev.nostafobic.qefto.phonecopy.notHere(context, RestoreBook.get(context)) }); first.channel.away = false
        assertEquals("with the reason", mapOf("made.app1" to "", "made.app2" to "Install cancelled."), RestoreBook.get(context).apps)
    }

    // ---- A new copy beside the old one, or in its place ------------------------------------------------------------------------

    @Test fun aNewCopyLeavesTheOldOneUntilItsComplete() {
        for (drop in listOf(false, true)) {
            clean(); contacts.tables.clear()
            val id = oldPhone(people = 3, calls = 3)
            person("New", "01999999999"); call(99)
            SwitchBook.update(context) { it.copy(id = id, created = 1, label = "Phone") }
            SwitchBook.startClean(context, drop)
            val s = SwitchBook.get(context)
            assertNotEquals(id, s.id); assertEquals(0f, PhoneCopy.redo(context, s))
            assertEquals("Making a new copy", Standing.say(Facts(1, pieces = mapOf(Piece.Contacts to PieceFacts(3, 3, last = 1)), redo = 0f), "").big)
            runBlocking { PhoneCopy.copy(context, first.engine, all = true) }
            assertTrue("the list is there, the apps' files aren't: the old one stays", PhoneSets.of(first.engine.index, id) != null)
            runBlocking { for (stores in listOf(false, true)) AppFiles.send(context, first.engine, { PhoneSets.apps(first.engine.index, s.id) }, stores) { source, parent, _ -> first.engine.upload(source, parent) } }
            assertEquals("drop=$drop", drop, PhoneSets.of(first.engine.index, id) == null)
            assertNull(PhoneCopy.redo(context, SwitchBook.get(context))); assertEquals("" to "", SwitchBook.get(context).let { it.replaces to it.beside })
        }
    }

    @Test fun itsRememberedAsItWas() {
        val id = oldPhone(people = 2, calls = 2)
        begin(id, skip = setOf("Documents")); RestoreBook.update(context) { it.copy(later = setOf("x"), apps = mapOf("a.b" to "why"), done = mapOf(Piece.Contacts to Tally(5, 1, 2, 1, 1, "No"))) }
        val s = RestoreBook.get(context)
        assertEquals(s, RestoreBook.read(RestoreBook.json(s).toString())); RestoreBook.forgetForTest(); assertEquals(s, RestoreBook.get(context))
        assertEquals("nothing readable: nothing going", false, RestoreBook.read("{").going)
        val card = PhoneCopy.card(SwitchBook.get(context), listOf("@a"), listOf("DCIM/Camera"), mapOf("calls" to listOf("@a", "@b")))
        assertEquals(card, dev.nostafobic.qefto.phonecopy.PhoneCard.read(card.json().toString())); assertNull(dev.nostafobic.qefto.phonecopy.PhoneCard.read("""{"id":"x"}""").folders)
        assertEquals("DCIM/Camera", PhoneCopy.inside("/storage/emulated/0/DCIM/Camera", "/storage/emulated/0")); assertEquals("Papers", PhoneCopy.inside("/storage/1234-ABCD/Work/Papers", "/storage/emulated/0"))
    }
}
