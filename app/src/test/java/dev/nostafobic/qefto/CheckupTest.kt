package dev.nostafobic.qefto

import android.Manifest
import android.content.Context
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.CloudBackend
import dev.nostafobic.qefto.cloud.ChannelMessage
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudIndex
import dev.nostafobic.qefto.cloud.CloudSource
import dev.nostafobic.qefto.cloud.CloudTransferException
import dev.nostafobic.qefto.cloud.SessionFact
import dev.nostafobic.qefto.cloud.WayBack
import dev.nostafobic.qefto.cloud.otherDevices
import dev.nostafobic.qefto.phonecopy.Answer
import dev.nostafobic.qefto.phonecopy.Call
import dev.nostafobic.qefto.phonecopy.CallsFile
import dev.nostafobic.qefto.phonecopy.Check
import dev.nostafobic.qefto.phonecopy.CheckId
import dev.nostafobic.qefto.phonecopy.CheckRun
import dev.nostafobic.qefto.phonecopy.CheckSource
import dev.nostafobic.qefto.phonecopy.Checkup
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.CopySource
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.Fix
import dev.nostafobic.qefto.phonecopy.FolderFact
import dev.nostafobic.qefto.phonecopy.GetBack
import dev.nostafobic.qefto.phonecopy.Holder
import dev.nostafobic.qefto.phonecopy.KindState
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.Locked
import dev.nostafobic.qefto.phonecopy.Looked
import dev.nostafobic.qefto.phonecopy.Mark
import dev.nostafobic.qefto.phonecopy.PhoneCopy
import dev.nostafobic.qefto.phonecopy.PhoneSets
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.PieceFacts
import dev.nostafobic.qefto.phonecopy.Proof
import dev.nostafobic.qefto.phonecopy.Reach
import dev.nostafobic.qefto.phonecopy.ReadBack
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.SwitchState
import dev.nostafobic.qefto.phonecopy.Taken
import dev.nostafobic.qefto.phonecopy.Standing
import dev.nostafobic.qefto.phonecopy.Told
import dev.nostafobic.qefto.phonecopy.WhatsAppFact
import dev.nostafobic.qefto.phonecopy.lastCopy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 3.0.0 (docs/v3/03-checkup.md › Done when): every answer can be produced, and none of them says "good to go" with something
 * open, skipped or unseen; and a copy broken on purpose is caught, against a Telegram channel in memory.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckupTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val now = 1_800_000_000_000L
    private fun days(n: Int) = TimeUnit.DAYS.toMillis(n.toLong())
    private val me = Holder("a", "@me", "1f2e")
    private val before = PhoneCopy.sources
    private val can = CopyKind.entries.toSet()

    @Before @After fun clean() {
        runCatching { androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build()) }
        SwitchBook.resetForTest(context); CheckRun.setForTest(null); PhoneCopy.sources = before
        CameraBackup.save(context, CameraBackup.Settings())
    }

    // ---- The rules ---------------------------------------------------------------------------------------------------------------

    private val good = Known(Facts(now, lastRun = now - 1000, pieces = Piece.entries.associateWith { PieceFacts(40, 40, last = now - 1000) }),
        folders = listOf(FolderFact("/x/Camera", "Camera", 10, 10, true), FolderFact("/x/Documents", "Documents", 5, 5, true)), whatsapp = WhatsAppFact(now - days(1), on = true, safe = true))
    private val book = SwitchState(id = "ab", label = "Galaxy A54", created = 1, on = can, kinds = can.associateWith { KindState(now - 1000, 40, "s") },
        checked = Told(typed = mapOf(me.key to now - days(3)), said = mapOf("codes:g" to now - days(1), "google" to now - days(1))))
    private val looked = Looked(now, listOf(me), listOf(Reach("@me", WayBack(1, password = true, email = true, days = 548))), mapOf(CopyKind.Contacts to ReadBack(318), CopyKind.Calls to ReadBack(452)),
        listOf(Locked("g", "Google Authenticator")), whatsapp = true, google = true, proof = Proof(3, 3))

    private fun checks(known: Known = good, book: SwitchState = this.book, looked: Looked = this.looked, may: (CopyKind) -> Boolean = { true }, can: Set<CopyKind> = this.can) =
        Checkup.plan(looked).map { Checkup.check(it, known, book, looked, now, may, can)!! }
    private fun List<Check>.of(id: CheckId) = first { it.id == id }.let { Triple(it.mark, it.words, it.fix) }
    private fun SwitchState.tell(change: (Told) -> Told) = copy(checked = change(checked))
    private fun Known.piece(p: Piece, f: PieceFacts) = copy(facts = facts.copy(pieces = facts.pieces + (p to f)))

    @Test fun everythingInOrderIsGoodToGo() {
        val a = Checkup.answer(checks())
        assertEquals("You're good to go", a.big); assertTrue(a.good)
        assertEquals(listOf(CheckId.Codes, CheckId.Google), a.said.map { it.id }); assertEquals(9, a.safe.size)
        assertEquals("318 and 452 · all safe", checks().of(CheckId.People).second)
        // What isn't on this phone isn't asked about.
        assertEquals(8, Checkup.plan(Looked(now)).size)
    }

    @Test fun gettingBackIn() {
        val never = checks(book = book.tell { it.copy(typed = emptyMap()) })
        assertEquals(Triple(Mark.Not, "Not tested", Fix.Test), never.of(CheckId.Way))
        assertEquals("the passphrase was changed since", Mark.Not, checks(looked = looked.copy(holders = listOf(me.copy(lock = "other")))).of(CheckId.Way).first)
        assertEquals("half a year ago is too long", Mark.Not, checks(book = book.tell { it.copy(typed = mapOf(me.key to now - days(181))) }).of(CheckId.Way).first)
        assertEquals("only said", Mark.Said, checks(book = book.tell { it.copy(typed = emptyMap(), said = it.said + ("paper:${me.key}" to now)) }).of(CheckId.Way).first)
        val two = looked.copy(holders = listOf(me, Holder("b", "@work", "77")))
        assertEquals("both accounts hold something of this phone", "Not tested: @work", checks(looked = two).of(CheckId.Way).second)
        assertEquals("Your cloud isn't open", checks(looked = looked.copy(holders = emptyList())).of(CheckId.Way).second)
    }

    @Test fun whatTelegramSays() {
        fun says(vararg w: WayBack?) = checks(looked = looked.copy(telegram = w.mapIndexed { i, it -> Reach("@$i", it) })).of(CheckId.Telegram)
        assertEquals("Open on 1 other device, two-step password on", says(WayBack(1, true, true, 548)).second)
        assertEquals("Open on 2 other devices", says(WayBack(2, false, false, 548)).second)
        assertEquals(Triple(Mark.Not, "Open on no other device", Fix.How), says(WayBack(0, true, true, 548)))
        assertEquals("Two-step password without a recovery email", says(WayBack(1, true, false, 548)).second)
        assertEquals("Deleted after 30 days without use", says(WayBack(1, true, true, 30)).second)
        assertEquals("no answer is never safe", Triple(Mark.Not, "Telegram didn't answer. Is the phone online?", Fix.Again), says(null))
        assertEquals("the worse of two accounts", "@1: Open on no other device", says(WayBack(3, true, true, 548), WayBack(0, true, true, 548)).second)
        assertEquals(Mark.Not, checks(looked = looked.copy(telegram = null)).of(CheckId.Telegram).first)
    }

    /** Telegram's own app on this phone is a session too, and gone with the phone. */
    @Test fun thisPhonesOwnTelegramIsNoOtherDevice() {
        val t = now - days(1)
        val here = listOf(SessionFact("Qefto · samsung SM-A546B", true, now), SessionFact("samsung SM-A546B", false, t))
        assertEquals(0, otherDevices(here, "SM-A546B", now))
        assertEquals(1, otherDevices(here + SessionFact("Desktop", false, t), "SM-A546B", now))
        assertEquals("a tablet nobody has used for months", 0, otherDevices(here + SessionFact("iPad", false, now - days(90)), "SM-A546B", now))
    }

    @Test fun photosAndFolders() {
        val left = good.piece(Piece.Photos, PieceFacts(40, 28, last = now))
        assertEquals(Triple(Mark.Not, "12 not in the cloud yet", Fix.BackUp), checks(left).of(CheckId.Photos))
        assertEquals("backing up doesn't help photos outside", Fix.Look, checks(left.copy(outside = 3)).of(CheckId.Photos).third)
        assertEquals(Mark.Said, checks(left, book.tell { it.copy(said = it.said + ("photos" to now)) }).of(CheckId.Photos).first)
        assertEquals(Mark.Out, checks(left, book.copy(out = setOf(Piece.Photos))).of(CheckId.Photos).first)
        assertEquals("can't look: not safe", Mark.Not, checks(good.copy(files = false)).of(CheckId.Photos).first)
        val off = good.copy(folders = good.folders + FolderFact("/x/Music", "Music", 9, 0, false))
        assertEquals(Triple(Mark.Not, "Music isn't backed up", Fix.TurnOn), checks(off).of(CheckId.Folders))
        assertEquals("2 folders aren't backed up", checks(off.copy(folders = off.folders + FolderFact("/x/Movies", "Movies", 2, 0, false))).of(CheckId.Folders).second)
        // A photo on its way is said once, with the photos.
        assertEquals(Mark.Safe, checks(good.copy(folders = listOf(FolderFact("/x/Camera", "Camera", 10, 9, true)))).of(CheckId.Folders).first)
        assertEquals("1 file is still on its way", checks(good.copy(folders = listOf(FolderFact("/x/Camera", "Camera", 10, 9, true, others = 1)))).of(CheckId.Folders).second)
        // WhatsApp's folder is WhatsApp's own line.
        val whats = good.copy(folders = good.folders + FolderFact("/x/Android/media/com.whatsapp/WhatsApp", "WhatsApp", 2840, 0, false), whatsapp = WhatsAppFact(now, on = false, safe = false), hasWhatsApp = true)
        assertEquals(Mark.Safe to "Its folder isn't backed up", checks(whats).let { it.of(CheckId.Folders).first to it.of(CheckId.WhatsApp).second })
        assertEquals("without WhatsApp installed its old folder is a folder like any other", "WhatsApp isn't backed up", checks(whats.copy(hasWhatsApp = false), looked = looked.copy(whatsapp = false)).of(CheckId.Folders).second)
    }

    @Test fun whatsAppsOwnBackup() {
        fun says(w: WhatsAppFact?, b: SwitchState = book) = checks(good.copy(whatsapp = w), b).of(CheckId.WhatsApp)
        assertEquals("Its chat backup is 21 days old".replace("21 days", "3 weeks"), says(WhatsAppFact(now - days(21), true, true)).second)
        assertEquals("It has no chat backup yet", says(WhatsAppFact(0, true, false)).second)
        assertEquals("Its newest files are still on their way", says(WhatsAppFact(now - days(1), true, false)).second)
        assertEquals(Mark.Not, says(null).first)
        assertEquals(Mark.Said, says(null, book.tell { it.copy(said = it.said + ("whatsapp" to now)) }).first)
        assertEquals("what was said gets old", Mark.Not, says(null, book.tell { it.copy(said = it.said + ("whatsapp" to now - days(91))) }).first)
    }

    @Test fun contactsAndCallsAreReadBack() {
        fun says(contacts: ReadBack?, calls: ReadBack? = ReadBack(452), b: SwitchState = book, may: (CopyKind) -> Boolean = { true }) =
            checks(book = b, looked = looked.copy(read = listOfNotNull(contacts?.let { CopyKind.Contacts to it }, calls?.let { CopyKind.Calls to it }).toMap()), may = may).of(CheckId.People)
        assertEquals(Triple(Mark.Not, "The copy of your contacts is damaged", Fix.Copy), says(ReadBack(0, state = ReadBack.State.Damaged)))
        assertEquals(Triple(Mark.Not, "1 call isn't in the copy yet", Fix.Copy), says(ReadBack(318), ReadBack(453, 1)))
        assertEquals(Mark.Not, says(ReadBack(0, state = ReadBack.State.Away)).first)
        assertEquals("never looked at", Mark.Not, says(null).first)
        assertEquals(Triple(Mark.Not, "Calls are turned off", Fix.TurnOn), says(ReadBack(318), b = book.copy(on = book.on - CopyKind.Calls)))
        assertEquals("a permission taken away", "Turned off", says(ReadBack(318), may = { false }).second)
        assertEquals("one left out is named, and the other still has to be right", Mark.Out to "Calls are left out",
            says(ReadBack(318), null, book.copy(on = book.on - CopyKind.Calls, out = setOf(Piece.Calls))).let { it.first to it.second })
        assertEquals(Mark.Not, says(ReadBack(318, 2), null, book.copy(on = book.on - CopyKind.Calls, out = setOf(Piece.Calls))).first)
    }

    @Test fun messagesAndAppsAreNeverSafeWhileTheyCantBeCopied() {
        val two = setOf(CopyKind.Contacts, CopyKind.Calls)
        assertEquals("named, and nobody is asked to settle it (N-455)", Triple(Mark.Blind, "Not possible yet", null), checks(can = two).of(CheckId.Messages))
        assertEquals("also where it was left out before", Mark.Blind, checks(book = book.copy(out = setOf(Piece.Messages)), can = two).of(CheckId.Messages).first)
        val rest = Checkup.answer(checks(can = can - CopyKind.Messages))
        assertEquals("You're good to go" to "Everything Qefto can check is safe. Only your messages stay on this phone: Android keeps them from other apps.", rest.big to rest.small); assertEquals(listOf(CheckId.Messages), rest.cannot.map { it.id })
        assertEquals(Mark.Not, checks(can = two).of(CheckId.Apps).first)
        assertEquals(Mark.Out, checks(known = good.piece(Piece.Messages, PieceFacts(40, 3, last = now)), book = book.copy(out = setOf(Piece.Messages))).of(CheckId.Messages).first)
    }

    @Test fun theProof() {
        fun says(p: Proof?) = checks(looked = looked.copy(proof = p)).of(CheckId.Proof)
        assertEquals("3 files came back the same", says(Proof(3, 3)).second)
        assertEquals(Triple(Mark.Not, "“IMG_1.jpg” didn't come back the same", Fix.Look), says(Proof(3, 2, listOf("IMG_1.jpg"))))
        assertEquals(Fix.Again, says(Proof(3, 2, away = true)).third)
        assertEquals("nothing tried proves nothing", Mark.Not, says(null).first); assertEquals(Mark.Not, says(Proof(0, 0)).first)
        val broken = Checkup.answer(checks(good.copy(files = false), looked = looked.copy(proof = Proof(3, 2, listOf("a")))))
        assertEquals("a broken copy comes first", CheckId.Proof, broken.open.first().id)
    }

    @Test fun skippingIsNamedAndNeverGood() {
        val a = Checkup.answer(checks(book = book.tell { it.copy(typed = emptyMap(), said = emptyMap(), skipped = setOf("way", "google")) }.copy()))
        assertEquals("1 thing isn't safe yet", a.big)
        val b = Checkup.answer(checks(book = book.tell { it.copy(typed = emptyMap(), said = mapOf("codes:g" to now), skipped = setOf("way", "google")) }))
        assertEquals("Good to go, except 2 you skipped" to "Your passphrase, Google's own backup", b.big to b.small); assertFalse(b.good)
    }

    /** N-456: Home said "1 thing" and the checkup "3 things" of the same phone. Right after a checkup the two say the same number. */
    @Test fun homeAndTheCheckupCountTheSame() {
        val r = Random(11)
        val seenCounts = HashSet<Int>()
        repeat(3_000) { n ->
            fun ok(p: Double = 0.85) = r.nextDouble() < p
            val whats = ok(0.5)
            val files = List(r.nextInt(1, 5)) { FolderFact("/x/$it", "$it", 5, if (ok()) 5 else 3, ok(), others = if (ok()) 0 else 2) }
            val kinds = can.associateWith { r.nextInt(1, 50) }
            val pieces = mapOf(Piece.Photos to r.nextInt(1, 50).let { PieceFacts(it, if (ok()) it else it - 1, last = now - 1000) },
                Piece.Folders to PieceFacts(files.size, files.count { it.kept }, last = now - 1000)) +
                can.associate { k -> k.piece to PieceFacts(kinds.getValue(k), if (k == CopyKind.Apps && !ok()) 0 else kinds.getValue(k), on = true, last = now - 1000) }
            val known = Known(Facts(now, lastRun = now - 1000, pieces = pieces), folders = files, whatsapp = if (ok()) WhatsAppFact(now - days(if (ok()) 1 else 30), ok(), ok()) else null, hasWhatsApp = whats)
            val told = Told(if (ok()) mapOf(me.key to now - days(3)) else emptyMap(), listOf("codes:g", "google", "whatsapp", "photos").filter { ok(0.7) }.associateWith { now - days(1) })
            val b = book.copy(lastRun = now - 1000, checked = told)
            val seen = looked.copy(telegram = listOf(Reach("@me", WayBack(if (ok()) 1 else 0, password = true, email = true, days = 548))), whatsapp = whats, google = ok(0.5),
                read = mapOf(CopyKind.Contacts to ReadBack(9, if (ok()) 0 else 1), CopyKind.Calls to ReadBack(9)), proof = Proof(3, if (ok()) 3 else 2, if (ok()) emptyList() else listOf("x")))
            val a = Checkup.answer(checks(known, b, seen))
            val home = Checkup.home(known, b.copy(checked = told.copy(at = now, open = a.open.mapTo(HashSet()) { it.id.key })), now)
            val counted = a.open.sumOf { it.things }
            assertEquals("$n: checkup ${a.open.map { it.id to it.words }} · Home ${Standing.open(home)} and ${home.beyond}", counted, Standing.open(home).size + home.beyond.size)
            if (counted > 0) assertEquals("$n", a.big, Standing.say(home, "x").big)
            seenCounts += counted
        }
        assertTrue("from none to many: $seenCounts", seenCounts.containsAll(listOf(0, 1, 2, 3, 4, 5)))
    }

    /** rc1's checkup kept messages as open; they don't come back on Home through that. */
    @Test fun whatCantBeCopiedIsntCountedFromAnOlderCheckup() {
        val known = good.copy(facts = good.facts.copy(cannot = setOf(Piece.Messages), lastRun = now - days(1)))
        val before = book.copy(checked = book.checked.copy(at = now, open = setOf("messages")))
        assertEquals(emptyList<CheckId>(), Checkup.home(known, before, now).beyond)
        assertEquals("as rc1 had it", listOf(CheckId.Messages), Checkup.home(good.copy(facts = good.facts.copy(lastRun = now - days(1))), before, now).beyond)
    }

    /** The rule above all, against 6,000 random phones. */
    @Test fun goodToGoIsNeverSaidTooSoon() {
        val r = Random(3)
        var goods = 0
        repeat(6_000) { n ->
            // Mostly right, so that "good to go" is reached often enough to be tested.
            fun ok(p: Double = 0.95) = r.nextDouble() < p
            val pieces = Piece.entries.associateWith { val t = r.nextInt(0, 50); PieceFacts(t, if (ok()) t else r.nextInt(0, t + 1), on = ok(), last = when { ok() -> now - 1000; ok(0.5) -> 0L; else -> now - days(9) }) }
            val known = Known(Facts(now, telegram = ok(), lastRun = if (ok()) now - 1000 else now - days(8), pieces = pieces),
                folders = List(r.nextInt(0, 4)) { FolderFact("/x/$it", "$it", 5, if (ok()) 5 else 3, ok(), others = if (ok()) 0 else 2) }, outside = if (ok()) 0 else 2, files = ok(),
                whatsapp = if (ok()) WhatsAppFact(if (ok()) now - days(1) else now - days(30), ok(), ok()) else null)
            val b = book.copy(on = can.filterTo(HashSet()) { ok() }, out = Piece.entries.filterTo(HashSet()) { !ok() }, checked = Told(
                if (ok()) mapOf(me.key to now - days(if (ok()) 3 else 300)) else emptyMap(), listOf("codes:g", "google", "whatsapp", "photos", "paper:${me.key}").filter { ok(0.8) }.associateWith { now - days(if (ok()) 1 else 100) },
                CheckId.entries.filter { !ok(0.97) }.mapTo(HashSet()) { it.key }))
            val seen = looked.copy(telegram = if (ok()) listOf(Reach("@me", if (ok()) WayBack(if (ok()) 1 else 0, ok(), ok(), if (ok()) 548 else 30) else null)) else null,
                read = can.filter { ok() }.associateWith { ReadBack(9, if (ok()) 0 else 1, if (ok()) ReadBack.State.Read else ReadBack.State.entries.random(r)) },
                proof = if (ok()) Proof(3, if (ok()) 3 else 2, if (ok()) emptyList() else listOf("x"), away = !ok()) else null, whatsapp = ok(0.5), codes = if (ok(0.5)) looked.codes else emptyList(), google = ok(0.5))
            val may = setOf(CopyKind.Contacts, CopyKind.Calls).associateWith { ok() }
            val all = checks(known, b, seen, { may[it] ?: true })
            val a = Checkup.answer(all)
            assertEquals("$n: every check is in the answer once", all.size, a.open.size + a.skipped.size + a.said.size + a.safe.size + a.cannot.size)
            assertEquals("$n: each open one has its button", 0, a.open.count { it.fix == null })
            if (a.big != "You're good to go") { assertFalse("$n", a.good); return@repeat }
            goods++
            fun said(k: String) = Checkup.saying(b.checked, k, now)
            assertTrue("$n: the way back in", (b.checked.typed[me.key] ?: 0) > now - days(180) || said("paper:${me.key}"))
            assertTrue("$n: Telegram", seen.telegram!!.single().says!!.let { it.others > 0 && (!it.password || it.email) && it.days > 31 })
            assertTrue("$n: photos", known.files && (pieces.getValue(Piece.Photos).let { it.safe >= it.total } || said("photos")))
            assertTrue("$n: folders", known.folders.all { it.on && it.others == 0 })
            assertTrue("$n: contacts and calls", listOf(CopyKind.Contacts, CopyKind.Calls).all { k -> k in b.on && may[k] == true && seen.read[k] == ReadBack(9) })
            assertTrue("$n: messages and apps", listOf(CopyKind.Messages, CopyKind.Apps).all { k -> pieces.getValue(k.piece).let { it.on && it.safe >= it.total } })
            assertTrue("$n: the proof", seen.proof!!.let { it.same == it.tried && it.damaged.isEmpty() && !it.away })
            assertTrue("$n: nothing skipped", a.skipped.isEmpty())
        }
        assertTrue("reached often enough to mean something: $goods", goods > 100)
    }

    @Test fun theDailyLookSpeaksOnlyOfWhatNoCopySettles() {
        val open = Answer(listOf(Check(CheckId.Photos, Mark.Not, "", Fix.BackUp), Check(CheckId.Folders, Mark.Not, "", Fix.TurnOn), Check(CheckId.Telegram, Mark.Not, "", Fix.How), Check(CheckId.WhatsApp, Mark.Not, "", Fix.Again)), emptyList(), emptyList(), emptyList())
        assertEquals(listOf(CheckId.Folders, CheckId.Telegram), Checkup.worse(emptySet(), open).map { it.id })
        assertEquals("not again", listOf(CheckId.Telegram), Checkup.worse(setOf("folders"), open).map { it.id })
    }

    @Test fun whatWasSaidIsKept() {
        val told = Told(mapOf("a:1" to 5L), mapOf("google" to 6L), setOf("way"), 7L, setOf("folders", "apps"))
        assertEquals(told, SwitchBook.read(SwitchBook.json(SwitchState(id = "x", checked = told)).toString()).checked)
        assertEquals("a book from before the checkup", Told(), SwitchBook.read("""{"v":1,"id":"x"}""").checked)
    }

    @Test fun theGetBackPageHoldsNoSecret() {
        val one = GetBack.steps("Galaxy A54", listOf("42"))
        assertEquals(listOf("Get Qefto: github.com/nostafobic-dev/qefto", "Sign in to Telegram with the number ending in 42", "Type the cloud passphrase, or the recovery key", "Open Switch › Restore and choose Galaxy A54"), one)
        assertEquals("Sign in to Telegram with each of these: the number ending in 42, Work", GetBack.steps("x", listOf("42", "Work"))[1])
        assertEquals("Sign in to Telegram with my number", GetBack.steps("x", emptyList())[1])
        assertTrue(GetBack.text(one).startsWith("If my phone is gone\n\n1. Get Qefto"))
    }

    // ---- Against a channel in memory ----------------------------------------------------------------------------------------------

    private class Channel : CloudBackend {
        override val maxPart: Long = 1L shl 30
        private val ids = java.util.concurrent.atomic.AtomicLong(100)
        private val texts = sortedMapOf<Long, String>()
        val documents = sortedMapOf<Long, ByteArray>()
        var offline = false
        override suspend fun sendText(text: String) = ids.incrementAndGet().also { synchronized(this) { texts[it] = text } }
        override suspend fun sendFile(file: File, caption: String?, progress: (Long) -> Unit) = ids.incrementAndGet().also { synchronized(this) { documents[it] = file.readBytes(); caption?.let { c -> texts[it] = c } } }
        override suspend fun messages() = synchronized(this) { (texts.keys + documents.keys).sorted().map { ChannelMessage(it, texts[it], it in documents, 0) } }
        override suspend fun fetch(id: Long, progress: (Long) -> Unit): File { if (offline) throw CloudTransferException("no internet"); return File.createTempFile("qefto-dl", ".bin").apply { writeBytes(documents.getValue(id)); deleteOnExit() } }
        override suspend fun release(id: Long) {}
        override suspend fun delete(ids: List<Long>) { synchronized(this) { ids.forEach { texts.remove(it); documents.remove(it) } } }
        override suspend fun texts(after: Long) = synchronized(this) { texts.filterKeys { it > after }.toList() }
        override suspend fun pinned(): Pair<Long, String>? = null
        override suspend fun pin(id: Long) {}
        /** One byte of a file changes, as on a bad disk. */
        fun hurt(id: Long) { documents[id] = documents.getValue(id).clone().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() } }
    }
    private val channel = Channel()
    private val cloud = CloudEngine(channel, CloudCrypto.randomKey(), File(context.cacheDir, "up").apply { mkdirs() })

    private fun onPhone(count: Int): File {
        val folder = File(context.filesDir, "Papers").apply { mkdirs() }
        CameraBackup.save(context, CameraBackup.Settings(folders = listOf(folder.path)))
        runBlocking {
            val home = cloud.makeFolder(CloudIndex.ROOT, "Papers", encrypted = true)
            for (i in 1..count) {
                val f = File(folder, "$i.txt").apply { writeText("paper $i ".repeat(50 * i)) }
                cloud.upload(CloudSource(f.name, f.length(), "text/plain", f.lastModified(), { f.inputStream() }, source = CameraBackup.folderKey(folder, f)), home.id)
            }
        }
        return folder
    }

    private inner class Source(private val known: Known = good, private val reach: WayBack? = WayBack(1, true, true, 548), private val on: Boolean = true) : CheckSource {
        override fun online(context: Context) = on
        override fun holders(context: Context) = listOf(me)
        override suspend fun engine(context: Context, account: String) = cloud
        override suspend fun wayBack(context: Context, account: String) = reach
        override suspend fun look(context: Context, tell: (Piece, Int, Int, Int) -> Unit): Known { tell(Piece.Photos, 40, 40, 40); tell(Piece.Folders, 2, 2, 0); return known }
    }

    @Test fun aFileBrokenOnPurposeIsCaught() = runBlocking {
        onPhone(3); CheckRun.source = Source()
        val seen = ArrayList<Pair<Int, Int>>()
        assertEquals(Proof(3, 3), CheckRun.prove(context, looked) { n, of -> seen += n to of })
        assertEquals("the count is real", listOf(1 to 3, 2 to 3, 3 to 3), seen)
        channel.hurt(channel.documents.keys.last())
        val broken = CheckRun.prove(context, looked) { _, _ -> }!!
        assertEquals(listOf(3, 2, 1), listOf(broken.tried, broken.same, broken.damaged.size)); assertFalse(broken.away)
        channel.offline = true
        assertEquals("no internet isn't damage", Proof(3, 0, away = true), CheckRun.prove(context, looked) { _, _ -> })
    }

    @Test fun aFileChangedSinceIsntTakenForBroken() = runBlocking {
        val folder = onPhone(3); CheckRun.source = Source()
        File(folder, "2.txt").writeText("written anew")
        assertEquals("two are still the same on both sides", Proof(2, 2), CheckRun.prove(context, looked) { _, _ -> })
        folder.deleteRecursively()
        assertNull("nothing to compare and nothing read back", CheckRun.prove(context, looked.copy(read = emptyMap())) { _, _ -> })
    }

    /** In flight mode it says so at once, and nothing that needs the cloud counts as safe. */
    @Test fun withoutTheInternetNothingIsTakenForSafe() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG)
        onPhone(3); CheckRun.source = Source(on = false); SwitchBook.update(context) { book }
        val began = System.currentTimeMillis()
        val found = CheckRun.run(context)
        assertTrue("at once", System.currentTimeMillis() - began < 5_000)
        // And the walk says the same: no tick for them, and words in place of a count that never happened.
        val went = CheckRun.current.value!!
        assertTrue("every step is over", went.steps.all { went.at[it]?.mark != null })
        for (s in went.steps.filter { it.asks }) { assertEquals("$s", dev.nostafobic.qefto.phonecopy.Mark.Not, went.at.getValue(s).mark); assertEquals("$s", 0, went.at.getValue(s).of); assertTrue("$s", went.at.getValue(s).words.isNotEmpty() && went.at.getValue(s).part < 1f) }
        assertEquals(listOf(Fix.Again, Fix.Again, Fix.Again), CheckRun.checks(context, good, found, now).let { all -> listOf(CheckId.Telegram, CheckId.People, CheckId.Proof).map { id -> all.of(id).third } })
    }

    /** What's left when a checkup breaks off: everything is open, nothing is good. */
    @Test fun aCheckupThatBreaksOffIsNeverGood() {
        val a = Checkup.answer(checks(good, looked = Looked(now), book = book.copy(checked = Told())))
        assertFalse(a.good); assertTrue(a.open.map { it.id }.containsAll(listOf(CheckId.Way, CheckId.Telegram, CheckId.People, CheckId.Proof)))
    }

    /** A check that found nothing due has copied nothing, so it's no last copy. */
    @Test fun theLastCopyHoldsEveryKind() {
        val two = listOf(CopyKind.Contacts, CopyKind.Calls)
        val b = book.copy(lastRun = now, kinds = mapOf(CopyKind.Contacts to KindState(now - days(1), 1), CopyKind.Calls to KindState(now, 1)))
        assertEquals(now - days(1), lastCopy(b, two)); assertEquals(0L, lastCopy(b.copy(kinds = emptyMap()), two)); assertEquals("contacts are turned off", now, lastCopy(b.copy(on = setOf(CopyKind.Calls)), two))
    }

    /** Calls as they are in the log, without Android's. */
    private class Calls(var calls: List<Call>) : CopySource {
        override val kind = CopyKind.Calls
        override val keep = 2
        override fun allowed(context: Context) = true
        override suspend fun count(context: Context) = calls.size
        override suspend fun take(context: Context, before: suspend () -> ByteArray?): Taken = CallsFile.merged(before()?.let { CallsFile.read(it) }.orEmpty(), calls, true).let { Taken(it.size, CallsFile.pack(it)) }
    }
    private fun call(n: Int) = Call(n * 1000L, "0171$n", 1, 5)

    /** Found while building the checkup: a damaged history stopped every copy after it, and an unchanged one was never sent anew. */
    @Test fun aDamagedHistoryIsPassedOverAndSentAnew() = runBlocking {
        val log = Calls((1..3).map(::call)); PhoneCopy.sources = listOf(log)
        val id = SwitchBook.setUp(context, setOf(CopyKind.Calls)).id
        var at = now
        suspend fun copy() = PhoneCopy.copy(context, cloud, all = true, clock = { at += 60_000; at })
        suspend fun inCloud() = PhoneSets.copies(cloud.index, id, CopyKind.Calls).map { runCatching { CallsFile.read(PhoneSets.read(cloud, it.node)).size }.getOrDefault(-1) }
        copy(); log.calls = listOf(call(4)); copy()
        assertEquals(listOf(4, 3), inCloud())
        channel.hurt(PhoneSets.copies(cloud.index, id, CopyKind.Calls).first().node.parts.first())
        assertEquals(listOf(-1, 3), inCloud())
        assertTrue(copy().failed.isEmpty())
        assertEquals("built on the one before it: nothing deleted on the phone is lost", 4, inCloud().first())
        // Without the internet nothing is taken for empty.
        channel.offline = true; log.calls = listOf(call(5))
        assertEquals(setOf(CopyKind.Calls), copy().failed)
        channel.offline = false
        copy(); assertEquals(5, inCloud().first())
    }

    @Test fun aWholeCheckup() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG)
        onPhone(3); CheckRun.source = Source()
        SwitchBook.update(context) { book.copy(on = emptySet(), out = setOf(Piece.Contacts, Piece.Calls, Piece.Messages, Piece.Apps), kinds = emptyMap()) }
        val found = CheckRun.run(context)
        assertEquals(Proof(3, 3), found.proof)
        val a = Checkup.answer(CheckRun.checks(context, good, found, now))
        assertEquals("Good to go, except 2 you skipped", a.big)
        assertEquals("the answer is remembered, for the daily look", emptySet<String>(), SwitchBook.get(context).checked.open)
        assertTrue(SwitchBook.get(context).checked.at > 0)
        // A folder nobody backs up turns up later.
        CheckRun.source = Source(good.copy(folders = good.folders + FolderFact("/x/Scans", "Scans", 3, 0, false)))
        assertEquals(listOf("Scans isn't backed up"), CheckRun.quiet(context, now).map { it.words })
        CheckRun.source = Source(); assertTrue(CheckRun.quiet(context, now).isEmpty())
    }
}
