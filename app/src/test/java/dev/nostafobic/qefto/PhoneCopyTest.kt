package dev.nostafobic.qefto

import android.content.Context
import dev.nostafobic.qefto.cloud.ChannelMessage
import dev.nostafobic.qefto.cloud.CloudBackend
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudIndex
import dev.nostafobic.qefto.cloud.CloudTransferException
import dev.nostafobic.qefto.phonecopy.Call
import dev.nostafobic.qefto.phonecopy.CallsFile
import dev.nostafobic.qefto.phonecopy.ContactRow
import dev.nostafobic.qefto.phonecopy.ContactsFile
import dev.nostafobic.qefto.phonecopy.ContactsFrom
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.CopySource
import dev.nostafobic.qefto.phonecopy.Every
import dev.nostafobic.qefto.phonecopy.Person
import dev.nostafobic.qefto.phonecopy.PhoneCopy
import dev.nostafobic.qefto.phonecopy.PhoneSets
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.SameNumber
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.Taken
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 3.0.0 (docs/v3/02-switch-home.md, 04-contacts-and-calls.md): Switch's own copies, against a Telegram channel in memory. Two
 * phones of one model never mix, nothing counts before it has arrived, an older copy goes only once the new one is there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhoneCopyTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val channel = Channel()
    private val key = CloudCrypto.randomKey()
    private fun engine() = CloudEngine(channel, key, File(context.cacheDir, "up").apply { mkdirs() })
    private val cloud = engine()
    private var now = 1_800_000_000_000L
    private val before = PhoneCopy.sources

    private class Channel : CloudBackend {
        override val maxPart: Long = 1L shl 30
        private val ids = java.util.concurrent.atomic.AtomicLong(100)
        private val texts = sortedMapOf<Long, String>()
        val documents = sortedMapOf<Long, ByteArray>()
        /** Telegram refuses files while this is on. */
        var broken = false
        override suspend fun sendText(text: String) = ids.incrementAndGet().also { synchronized(this) { texts[it] = text } }
        override suspend fun sendFile(file: File, caption: String?, progress: (Long) -> Unit): Long {
            if (broken) throw CloudTransferException("no")
            progress(file.length())
            return ids.incrementAndGet().also { synchronized(this) { documents[it] = file.readBytes(); caption?.let { c -> texts[it] = c } } }
        }
        override suspend fun messages() = synchronized(this) { (texts.keys + documents.keys).sorted().map { ChannelMessage(it, texts[it], it in documents, 0) } }
        override suspend fun fetch(id: Long, progress: (Long) -> Unit): File = File.createTempFile("qefto-dl", ".bin").apply { writeBytes(synchronized(this@Channel) { documents[id] } ?: throw CloudTransferException("missing")); deleteOnExit() }
        override suspend fun release(id: Long) {}
        override suspend fun delete(ids: List<Long>) { synchronized(this) { ids.forEach { texts.remove(it); documents.remove(it) } } }
        override suspend fun texts(after: Long) = synchronized(this) { texts.filterKeys { it > after }.toList() }
        override suspend fun pinned(): Pair<Long, String>? = null
        override suspend fun pin(id: Long) {}
    }

    /** One kind that holds whatever the test says. */
    private class Made(override val kind: CopyKind, var text: String = "one", var count: Int = 1, override val keep: Int = 30) : CopySource {
        var may = true
        override fun allowed(context: Context) = may
        override suspend fun count(context: Context) = count
        override suspend fun take(context: Context, before: suspend () -> ByteArray?) = Taken(count, text.toByteArray(), 1)
    }

    private val people = Made(CopyKind.Contacts)
    private val calls = Made(CopyKind.Calls, keep = 2)

    @Before fun start() { SwitchBook.resetForTest(context); PhoneCopy.sources = listOf(people, calls) }
    @After fun end() { PhoneCopy.sources = before; SwitchBook.resetForTest(context) }

    private fun check(all: Boolean = false, on: CloudEngine = cloud) = runBlocking { PhoneCopy.copy(context, on, all, clock = { now }) }
    private fun later(hours: Long) { now += TimeUnit.HOURS.toMillis(hours) }

    @Test fun everythingIsCopiedOnceAndOnlyChangesAreSentAgain() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls))
        val first = check()
        assertEquals(setOf(CopyKind.Contacts, CopyKind.Calls), first.news.keys)
        val id = SwitchBook.get(context).id
        val set = PhoneSets.of(cloud.index, id)!!
        assertEquals("Phone backups", cloud.index.get(set.folder.parent)!!.name)
        assertEquals(1, PhoneSets.copies(cloud.index, id, CopyKind.Contacts).size)
        later(1)
        assertTrue("not due", check().news.isEmpty())
        later(3)
        people.text = "two"; calls.text = "two"
        assertEquals("calls after three hours, contacts the next day", setOf(CopyKind.Calls), check().news.keys)
        later(24)
        calls.text = "two"
        assertEquals("unchanged calls aren't sent again", setOf(CopyKind.Contacts), check().news.keys)
        assertEquals("but they were looked at, so they're up to date", now, SwitchBook.get(context).kinds[CopyKind.Calls]!!.at)
        assertEquals(2, PhoneSets.copies(cloud.index, id, CopyKind.Contacts).size)
        assertEquals("the newest first", "two", String(runBlocking { PhoneSets.read(cloud, PhoneSets.copies(cloud.index, id, CopyKind.Contacts)[0].node) }))
    }

    @Test fun twoPhonesOfOneModelKeepTwoSets() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts)); people.text = "the old phone's"; check()
        val old = SwitchBook.get(context)
        // The new one: the same model, the same cloud, nothing on it yet.
        SwitchBook.resetForTest(context)
        SwitchBook.setUp(context, setOf(CopyKind.Contacts)); people.text = "empty"; people.count = 0
        val other = engine(); runBlocking { other.sync() }
        check(on = other)
        val new = SwitchBook.get(context)
        assertEquals("the same name to people", old.label, new.label)
        assertNotEquals(old.id, new.id)
        val sets = PhoneSets.all(other.index)
        assertEquals(setOf(old.id, new.id), sets.map { it.id }.toSet())
        assertEquals("their folders can be told apart", 2, sets.map { it.folder.name }.toSet().size)
        assertEquals("the empty phone wrote over nothing", "the old phone's", String(runBlocking { PhoneSets.read(other, sets.first { it.id == old.id }.newest.getValue(CopyKind.Contacts).node) }))
        assertEquals(old.label, sets[0].label)
        assertEquals(old.id, runBlocking { PhoneSets.card(other, sets.first { it.id == old.id }) }!!.id)
    }

    @Test fun nothingCountsBeforeItHasArrived() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls)); check()
        val was = SwitchBook.get(context).kinds
        later(24); people.text = "new"; calls.text = "new"; channel.broken = true
        val brought = check()
        assertEquals(setOf(CopyKind.Contacts, CopyKind.Calls), brought.failed)
        assertEquals("what didn't arrive changes nothing", was, SwitchBook.get(context).kinds)
        channel.broken = false
        assertEquals("the next check sends it", 2, check().news.size)
    }

    @Test fun aKindWithoutItsPermissionIsLeftAndTheRestGoesOn() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls)); people.may = false
        assertEquals(setOf(CopyKind.Calls), check().news.keys)
        assertEquals(null, SwitchBook.get(context).kinds[CopyKind.Contacts])
    }

    @Test fun olderCopiesGoButKeptOnesStay() {
        SwitchBook.setUp(context, setOf(CopyKind.Calls))
        val id = SwitchBook.get(context).id
        calls.text = "1"; check()
        runBlocking { PhoneSets.keep(cloud, PhoneSets.copies(cloud.index, id, CopyKind.Calls).single(), true) }
        for (i in 2..5) { later(24); calls.text = "$i"; check() }
        val left = PhoneSets.copies(cloud.index, id, CopyKind.Calls)
        assertEquals("two, and the kept one", listOf("5", "4", "1"), left.map { String(runBlocking { PhoneSets.read(cloud, it.node) }) })
        assertTrue(left.last().kept)
        runBlocking { PhoneSets.keep(cloud, left.last(), false) }
        assertFalse(PhoneSets.copies(cloud.index, id, CopyKind.Calls).last().kept)
    }

    /** N-449: the old copy goes only when the new one is complete, so there's never a day without one. */
    @Test fun aCleanCopyReplacesTheOldOneOnlyOnceItsComplete() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls)); check()
        val old = SwitchBook.get(context).id
        SwitchBook.resetForTest(context)
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls), replaces = old)
        SwitchBook.update(context) { it.copy(created = now + 1) }
        later(1)
        // Only the contacts arrive.
        PhoneCopy.sources = listOf(people, object : CopySource by calls { override suspend fun take(context: Context, before: suspend () -> ByteArray?): Taken = throw java.io.IOException() })
        check()
        assertTrue("the old one is still there", PhoneSets.of(cloud.index, old) != null)
        assertEquals(old, SwitchBook.get(context).replaces)
        PhoneCopy.sources = listOf(people, calls)
        calls.may = false; later(1); check(all = true)
        assertTrue("Android doesn't let Qefto read the calls: the old ones aren't given up", PhoneSets.of(cloud.index, old) != null)
        calls.may = true
        later(1); check()
        assertTrue("complete: now it goes", PhoneSets.of(cloud.index, old) == null)
        assertEquals("", SwitchBook.get(context).replaces)
        assertEquals(1, PhoneSets.all(cloud.index).size)
    }

    /** The review's point 4: another account for the phone's copies gets only what the first doesn't have. */
    @Test fun anAccountOfItsOwnGetsOnlyWhatTheFirstDoesntHave() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls)); check()
        val id = SwitchBook.get(context).id
        // The second account's cloud: another channel, another key.
        val second = CloudEngine(Channel(), CloudCrypto.randomKey(), File(context.cacheDir, "up2").apply { mkdirs() })
        SwitchBook.update(context) { it.copy(account = "1", moved = it.kinds) }
        later(25)
        assertTrue("nothing changed: nothing goes up twice", check(on = second).news.isEmpty())
        assertEquals(0, PhoneSets.copies(second.index, id, CopyKind.Contacts).size)
        later(25); people.text = "one more"
        assertEquals(setOf(CopyKind.Contacts), check(on = second).news.keys)
        assertEquals("the first keeps what it had", 1, PhoneSets.copies(cloud.index, id, CopyKind.Contacts).size)
        runBlocking { PhoneSets.describe(cloud, PhoneSets.of(cloud.index, id)!!, dev.nostafobic.qefto.phonecopy.PhoneCard(id, "Phone", 36, 1, with = listOf("@second")), now) }
        assertEquals("its card names the other account, so a new phone asks for it", listOf("@second"), runBlocking { PhoneSets.card(cloud, PhoneSets.of(cloud.index, id)!!) }!!.with)
        assertEquals("still one phone", 1, PhoneSets.all(cloud.index).size)
    }

    /** N-455: a name of its own, which a new phone shows, with the model under it. */
    @Test fun aPhonesNameIsInTheCloudToo() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts)); check()
        val id = SwitchBook.get(context).id
        val was = PhoneSets.of(cloud.index, id)!!
        runBlocking {
            PhoneSets.rename(cloud, was, "Mum's phone · the old one")
            PhoneSets.describe(cloud, PhoneSets.of(cloud.index, id)!!, dev.nostafobic.qefto.phonecopy.PhoneCard(id, "Mum's phone · the old one", 36, 1, model = "Galaxy A54"), now)
        }
        later(25); people.text = "one more"; check()
        assertEquals("the same folder, and no second one", was.folder.id, PhoneSets.of(cloud.index, id)!!.folder.id); assertEquals(1, PhoneSets.all(cloud.index).size)
        val seen = runBlocking { dev.nostafobic.qefto.phonecopy.OldPhones.look(listOf(dev.nostafobic.qefto.phonecopy.Place("@me", cloud.index, cloud))) }.single()
        assertEquals("Mum's phone · the old one" to "Galaxy A54", seen.label to seen.kind)
        assertEquals("a card from before says no model", "", dev.nostafobic.qefto.phonecopy.PhoneCard.read("""{"v":1,"id":"x","label":"Y"}""").model)
    }

    @Test fun contactsAsAFileEveryPhoneReads() {
        val card = dev.nostafobic.qefto.phonecopy.VCard.write(listOf(person("রহিম; চাচা, ঢাকা", "+8801712345678", photo = ByteArray(200) { 1 })))
        assertTrue(card.startsWith("BEGIN:VCARD\r\nVERSION:3.0\r\n") && card.endsWith("END:VCARD\r\n"))
        assertTrue("what the format uses itself is marked", card.contains("FN:রহিম\\; চাচা\\, ঢাকা"))
        assertTrue(card.contains("TEL;TYPE=CELL:+8801712345678"))
        assertTrue("lines of at most 75 bytes", card.split("\r\n").all { it.toByteArray().size <= 75 })
        assertEquals("no letter cut in two", card, String(card.toByteArray(), Charsets.UTF_8))
    }

    @Test fun howOften() {
        val h = TimeUnit.HOURS.toMillis(1)
        assertTrue(PhoneCopy.due(CopyKind.Calls, Every.Auto, 0, now))
        assertFalse(PhoneCopy.due(CopyKind.Calls, Every.Auto, now - 2 * h, now)); assertTrue(PhoneCopy.due(CopyKind.Calls, Every.Auto, now - 3 * h, now))
        assertFalse(PhoneCopy.due(CopyKind.Contacts, Every.Auto, now - 20 * h, now)); assertTrue(PhoneCopy.due(CopyKind.Contacts, Every.Hours, now - 3 * h, now))
        assertFalse(PhoneCopy.due(CopyKind.Calls, Every.Day, now - 20 * h, now)); assertTrue("the clock was set back", PhoneCopy.due(CopyKind.Calls, Every.Day, now + 5 * h, now))
    }

    /** One kind that keeps failing mustn't make the others look old, and a check that brought nothing at all isn't a good day. */
    @Test fun whatACheckMeansForTheDay() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls))
        fun today() = SwitchBook.get(context).nights.lastOrNull()
        PhoneCopy.passed(context, PhoneCopy.Brought(failed = setOf(CopyKind.Contacts, CopyKind.Calls), tried = 2), 0)
        assertEquals("Telegram didn't take the files" to false, today()!!.let { it.why to it.ran }); assertEquals(0L, SwitchBook.get(context).lastRun)
        PhoneCopy.passed(context, PhoneCopy.Brought(cut = true), 0)
        assertEquals("stopped before the first one", 0L, SwitchBook.get(context).lastRun)
        PhoneCopy.passed(context, PhoneCopy.Brought(mapOf(CopyKind.Calls to 6), setOf(CopyKind.Contacts), tried = 2), 3)
        assertEquals(listOf(6, 3, true), today()!!.let { listOf(it.calls, it.photos, it.ran) }); assertTrue(SwitchBook.get(context).lastRun > 0)
        assertEquals("nothing set up: nothing said", null, SwitchBook.resetForTest(context).let { PhoneCopy.passed(context, null, 5); today() })
    }

    @Test fun anHourlyCheckWithNothingDueHasNothingToDo() {
        assertFalse("not set up", PhoneCopy.anythingDue(context, now))
        SwitchBook.setUp(context, setOf(CopyKind.Contacts, CopyKind.Calls))
        assertTrue(PhoneCopy.anythingDue(context, now)); check()
        later(1); assertFalse(PhoneCopy.anythingDue(context, now))
        later(2); assertTrue("the calls, after three hours", PhoneCopy.anythingDue(context, now))
        calls.may = false; assertFalse("but not without being allowed to read them", PhoneCopy.anythingDue(context, now))
    }

    @Test fun theNightsSayWhatCameOrWhy() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts)); SwitchBook.update(context) { it.copy(created = now - TimeUnit.DAYS.toMillis(20)) }
        SwitchBook.ran(context, now - TimeUnit.DAYS.toMillis(1)) { it.copy(photos = it.photos + 3) }
        SwitchBook.ran(context, now) { it.copy(photos = it.photos + 41) }; SwitchBook.ran(context, now + 1000) { it.copy(calls = it.calls + 6) }
        SwitchBook.missed(context, "no Wi-Fi", now + 2000)
        val week = SwitchBook.week(SwitchBook.get(context), now)
        assertEquals(7, week.size)
        assertEquals("a day adds up, and a later miss doesn't undo it", listOf(41, 6, true), week.last().second.let { listOf(it.photos, it.calls, it.ran) })
        assertEquals(3, week[5].second.photos); assertFalse(week[4].second.ran)
        SwitchBook.missed(context, "no Wi-Fi", now - TimeUnit.DAYS.toMillis(2))
        assertEquals("no Wi-Fi", SwitchBook.week(SwitchBook.get(context), now)[4].second.why)
        assertEquals("remembered as it was", SwitchBook.get(context), SwitchBook.read(SwitchBook.json(SwitchBook.get(context)).toString()))
        assertEquals("nothing readable: as new", "", SwitchBook.read("{").id)
    }

    // ---- What's in the copies ------------------------------------------------------------------------------------------

    private fun person(name: String, vararg numbers: String, account: String = "com.google", starred: Boolean = false, photo: ByteArray? = null) = Person(listOf(Person.Part(account,
        listOf(ContactRow(Person.NAME, mapOf(1 to name))) + numbers.map { ContactRow(Person.PHONE, mapOf(1 to it, 2 to "2")) } + listOfNotNull(photo?.let { ContactRow(Person.PHOTO, emptyMap(), it) }), listOf("Family"))), starred)

    @Test fun contactsComeBackTheSameFromTheirFile() {
        val all = (1..1_000).map { person("Person $it", "+88017${10_000_000 + it}", starred = it % 50 == 0, photo = if (it % 10 == 0) ByteArray(300) { b -> b.toByte() } else null) } +
            person("রহিম চাচা", "০১৭১২৩৪৫৬৭৮", account = "") + person("O'Neil \"Bob\" <x>", "121", account = "com.android.sim")
        val packed = ContactsFile.pack(all)
        assertEquals(all, ContactsFile.read(packed))
        assertArrayEquals("the same contacts, the same bytes", packed, ContactsFile.pack(ContactsFile.read(packed)))
        assertEquals(ContactsFrom.Sim, all.last().from); assertEquals(ContactsFrom.Phone, all[1_000].from); assertEquals(ContactsFrom.Google, all[0].from)
    }

    @Test fun whatChangedBetweenTwoCopies() {
        val before = listOf(person("Mina", "01712345678"), person("Nadia", "01811111111"), person("Landlord", "01900000000"))
        val after = listOf(person("mina ", "+880 1712-345678"), person("Landlord", "01900000000"), person("Dr. Selim", "01555555555"), person("Nadia", "01622222222"))
        val (came, went) = ContactsFile.changes(before, after)
        assertEquals("a number written another way is the same person, another number isn't", listOf("Dr. Selim", "Nadia"), came.map { it.name })
        assertEquals(listOf("Nadia"), went.map { it.name })
    }

    @Test fun whereContactsLive() {
        for ((type, where) in mapOf("com.google" to ContactsFrom.Google, "" to ContactsFrom.Phone, "vnd.sec.contact.phone" to ContactsFrom.Phone, "com.oppo.contacts.device.local" to ContactsFrom.Phone,
            "vnd.sec.contact.sim" to ContactsFrom.Sim, "com.android.contacts.sim" to ContactsFrom.Sim, "com.oplus.contacts.sim1" to ContactsFrom.Sim, "com.android.exchange" to ContactsFrom.Other, "com.simple.mail" to ContactsFrom.Other))
            assertEquals(type, where, ContactsFrom.of(type))
    }

    @Test fun oneNumberWrittenInManyWays() {
        for ((a, b) in listOf("+880 1712-345678" to "01712345678", "008801712345678" to "01712345678", "+1 (415) 555-0132" to "4155550132", "16247" to "16247", "০১৭১২৩৪৫৬৭৮" to "01712345678")) {
            assertTrue("$a = $b", SameNumber.same(a, b)); assertEquals("$a = $b", SameNumber.key(a), SameNumber.key(b))
        }
        for ((a, b) in listOf("01712345678" to "01812345678", "121" to "1121", "16247" to "0216247", "" to "", "12345678" to "9999912345678")) assertFalse("$a ≠ $b", SameNumber.same(a, b))
    }

    @Test fun theCallHistoryOnlyGrows() {
        val old = (1..2_000).map { Call(it * 1_000L, "0171${1_000_000 + it}", it % 3 + 1, it % 90L, if (it % 2 == 0) "Name $it" else "") }
        assertEquals(old, CallsFile.read(CallsFile.pack(old)))
        // The phone forgot the first thousand, wrote one number another way, and has five new ones.
        val now = old.drop(1_000).mapIndexed { i, c -> if (i == 0) c.copy(number = "+88" + c.number) else c } + (1..5).map { Call(9_000_000L + it, "01555555555", 1, 10) }
        val merged = CallsFile.merged(old, now, keepDeleted = true)
        assertEquals("each call once", 2_005, merged.size)
        assertEquals("a second time adds nothing", merged.map { it.key }, CallsFile.merged(merged, now, keepDeleted = true).map { it.key })
        assertEquals("not kept, if that's what was chosen", 1_005, CallsFile.merged(old, now, keepDeleted = false).size)
    }

    @Test fun whatsInTheCloudIsReadByNobodyElse() {
        SwitchBook.setUp(context, setOf(CopyKind.Contacts)); people.text = "Farhana 01712345678"; check()
        assertTrue(channel.documents.values.none { String(it, Charsets.ISO_8859_1).contains("Farhana") })
        assertTrue(cloud.index.all().filter { it.source?.startsWith("phone:") == true }.all { it.encrypted })
        assertEquals(CloudIndex.ROOT, cloud.index.children(CloudIndex.ROOT).single { it.name == PhoneSets.FOLDER }.parent)
        assertEquals(setOf(Piece.Contacts), setOf(CopyKind.Contacts.piece))
    }
}
