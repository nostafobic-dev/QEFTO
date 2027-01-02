package dev.nostafobic.qefto

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.design.Lang
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.QeftoLang
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.ToastState
import dev.nostafobic.qefto.design.qeftoBackdrop
import dev.nostafobic.qefto.phonecopy.BackPage
import dev.nostafobic.qefto.phonecopy.BringingPage
import dev.nostafobic.qefto.phonecopy.ChoosePage
import dev.nostafobic.qefto.phonecopy.Coming
import dev.nostafobic.qefto.phonecopy.Drive
import dev.nostafobic.qefto.phonecopy.Drives
import dev.nostafobic.qefto.phonecopy.Emergency
import dev.nostafobic.qefto.phonecopy.EmergencyBook
import dev.nostafobic.qefto.phonecopy.EmergencyCheck
import dev.nostafobic.qefto.phonecopy.EmergencyContent
import dev.nostafobic.qefto.phonecopy.EmergencyException
import dev.nostafobic.qefto.phonecopy.EmergencyFile
import dev.nostafobic.qefto.phonecopy.EmergencyNotes
import dev.nostafobic.qefto.phonecopy.EmergencyPage
import dev.nostafobic.qefto.phonecopy.EmergencyRow
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.Health
import dev.nostafobic.qefto.phonecopy.Hold
import dev.nostafobic.qefto.phonecopy.HomePage
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.MadeFile
import dev.nostafobic.qefto.phonecopy.MadePage
import dev.nostafobic.qefto.phonecopy.Making
import dev.nostafobic.qefto.phonecopy.MakingPage
import dev.nostafobic.qefto.phonecopy.Mark
import dev.nostafobic.qefto.phonecopy.OfferPage
import dev.nostafobic.qefto.phonecopy.OldFolder
import dev.nostafobic.qefto.phonecopy.OldPhone
import dev.nostafobic.qefto.phonecopy.OpenPage
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.PieceFacts
import dev.nostafobic.qefto.phonecopy.Plan
import dev.nostafobic.qefto.phonecopy.Restore
import dev.nostafobic.qefto.phonecopy.RestoreBook
import dev.nostafobic.qefto.phonecopy.RestoreState
import dev.nostafobic.qefto.phonecopy.RestoreTab
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.SwitchSettingsPage
import dev.nostafobic.qefto.phonecopy.SwitchState
import dev.nostafobic.qefto.phonecopy.Tally
import dev.nostafobic.qefto.phonecopy.UnlockCard
import dev.nostafobic.qefto.phonecopy.Weigh
import dev.nostafobic.qefto.phonecopy.Where
import dev.nostafobic.qefto.ui.shell.LocalPagePadding
import dev.nostafobic.qefto.ui.shell.QeftoPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 3.0.0 (docs/v3/07-emergency-file.md): the emergency file's pages, as they look and what they say. Pictures: app/build/screenshots/emergency-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class EmergencyPagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var look by mutableStateOf("jade")
    private var name by mutableStateOf("")
    private var content by mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})
    private val now = 1_798_880_000_000L
    private val toast = ToastState()
    private val drives = Drives.look; private val files = EmergencyContent.files; private val root = EmergencyContent.root; private val work = Emergency.work; private val lock = Emergency.lock; private val seal = EmergencyBook.seal
    private val weigh = Weigh(1_800_000_000, 46_000_000_000)

    @Before fun begin() {
        EmergencyContent.files = { true }; EmergencyContent.root = { compose.activity.cacheDir }; Emergency.work = {}; EmergencyBook.seal = { _, _ -> "sealed" }
        Drives.look = { c -> listOf(Drive(Where.Card, "SanDisk SD card", File(c.cacheDir, "card").apply { mkdirs() }, Intent())) }
    }
    @After fun end() {
        Drives.look = drives; EmergencyContent.files = files; EmergencyContent.root = root; Emergency.work = work; Emergency.lock = lock; EmergencyBook.seal = seal; Emergency.setForTest(null); Restore.setForTest(null)
        Cloud.of(compose.activity, SwitchBook.account(compose.activity)).secrets.clear("master", "keychain")
        EmergencyBook.resetForTest(compose.activity); RestoreBook.resetForTest(compose.activity); SwitchBook.resetForTest(compose.activity); QeftoLang.set(compose.activity, Lang.English)
    }

    private fun shoot(name: String) {
        compose.waitForIdle()
        draw(name)
    }
    private fun draw(name: String) {
        val root = compose.activity.window.decorView
        val whole = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(whole)
            root.draw(canvas)
            val global = Class.forName("android.view.WindowManagerGlobal")
            @Suppress("UNCHECKED_CAST")
            val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(global.getMethod("getInstance").invoke(null)) as List<android.view.View>
            views.filter { it !== root && it.isShown && it.width > 0 }.forEach { it.draw(canvas) }
        }
        File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }.let { File(it, "$name.png") }.outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun page(key: String, c: @androidx.compose.runtime.Composable () -> Unit) {
        val first = name.isEmpty()
        if (!first) { compose.runOnUiThread { content = c; name = key }; return }
        content = c; name = key
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look)) { Box(Modifier.fillMaxSize().qeftoBackdrop()) {
                CompositionLocalProvider(LocalPagePadding provides PaddingValues(16.dp, 40.dp, 16.dp, 90.dp), LocalToast provides toast) { key(name) { content() } }
            } }
        }
    }
    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
    /** As on a phone whose cloud was opened once. */
    private fun cloud() = Cloud.of(compose.activity, SwitchBook.account(compose.activity)).secrets.run { putPlain("master", "x"); putPlain("keychain", "x") }
    private val slow = Known(Facts(now, pieces = Piece.entries.associateWith { PieceFacts(100, 40, last = now) }, lastRun = now, hold = Hold.Slow, hours = 9))

    private val counts = mapOf(Piece.Photos to 8214, Piece.Contacts to 318, Piece.Calls to 452, Piece.Folders to 5, Piece.Apps to 42)
    private val made = MadeFile("f1", now, Where.Usb, "SanDisk USB drive", "Qefto emergency 2026-12-30", true, 46_200_000_000, 24, true, "sha", counts = counts)
    private val small = made.copy(everything = false, bytes = 1_810_000_000, pieces = 1, counts = counts - Piece.Photos - Piece.Folders)
    private val making = Making("f1", now, Where.Usb, "SanDisk USB drive", "content://x", "Qefto emergency 2026-12-30", true, "{}", "k")

    @Test fun makingOne() {
        cloud(); var went = ""
        page("choose") { ChoosePage(slow, null, {}, { d -> went = d.name }, {}, weigh) }; shoot("emergency-choose")
        compose.onNodeWithText("Telegram needs about 9 hours. A USB drive needs minutes.").assertIsDisplayed()
        compose.onNodeWithText("Make the file").assertIsNotEnabled()
        tap("SD card"); shoot("emergency-choose-card"); compose.onNodeWithText("Make the file").assertIsEnabled()
        tap("Everything"); compose.onNodeWithText("What's on the SD card isn't in it.").assertExists()
        // A passphrase of its own: eight letters at least, and twice the same.
        compose.onNode(isToggleable()).performScrollTo().performClick(); compose.onNodeWithText("Make the file").assertIsNotEnabled()
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("a long sentence"); fields[1].performTextInput("a long sentenxe"); compose.onNodeWithText("The two don't match.").assertExists(); compose.onNodeWithText("Make the file").assertIsNotEnabled()
        fields[0].performScrollTo(); shoot("emergency-choose-own")
        tap("Another device"); shoot("emergency-choose-device"); tap("Open the Hub"); assertEquals("Hub", went)
    }

    /** Nobody is held up: without files it says so, and what doesn't fit is said before anything is written. */
    @Test fun whatsInTheWay() {
        page("none") { ChoosePage(null, null, {}, {}, {}, Weigh(1_800_000_000, Long.MAX_VALUE / 2)) }
        compose.onNodeWithText("It's the only way in. There's no recovery key.").assertExists()
        tap("SD card"); tap("Everything"); compose.onNodeWithText("Needs", substring = true).assertExists(); shoot("emergency-choose-full")
        EmergencyContent.files = { false }
        page("files") { ChoosePage(null, made, {}, {}, {}, weigh) }; tap("Everything"); shoot("emergency-choose-files"); compose.onNodeWithText("Allow").assertExists()
        Drives.look = { emptyList() }; tap("SD card"); assertEquals("There's no SD card in this phone.", toast.current?.text)
    }

    @Test fun howFarItIs() {
        // While it counts its bar never stands still, so the clock is turned by hand.
        compose.mainClock.autoAdvance = false; page("count") { MakingPage(making, Emergency.Going()) {} }; compose.mainClock.advanceTimeBy(600); draw("emergency-making-count")
        compose.runOnUiThread { content = { MakingPage(making, Emergency.Going(false, false, 12_400_000_000, 46_000_000_000)) {} }; name = "write" }; compose.mainClock.advanceTimeBy(600); compose.mainClock.autoAdvance = true
        page("write") { MakingPage(making, Emergency.Going(false, false, 12_400_000_000, 46_000_000_000)) {} }; shoot("emergency-making")
        page("read") { MakingPage(making, Emergency.Going(false, true, 31_000_000_000, 46_200_000_000)) {} }; shoot("emergency-making-read")
        page("gone") { MakingPage(making, Emergency.Going(false, false, 12_400_000_000, 46_000_000_000, true, EmergencyException.Why.Gone)) {} }; shoot("emergency-making-gone")
        tap("Give it up"); shoot("emergency-give-up"); compose.onNodeWithText("Keep it").performClick()
    }

    @Test fun whatWasMade() {
        page("usb") { MadePage(made, {}, {}, {}) }; shoot("emergency-made")
        compose.onNodeWithText("Made, read back and compared").assertIsDisplayed()
        tap("Try the passphrase now"); shoot("emergency-try")
        page("phone") { MadePage(small.copy(where = Where.Phone, place = ""), {}, {}, {}) }; shoot("emergency-made-phone")
        compose.onNodeWithText("On this phone it isn't safe yet").assertIsDisplayed()
        page("device") { MadePage(small.copy(where = Where.Device, place = "Galaxy Tab", arrived = false), {}, {}, {}) }; shoot("emergency-made-device")
        compose.onNodeWithText("Ready to be sent").assertIsDisplayed()
        page("there") { MadePage(small.copy(where = Where.Device, place = "Galaxy Tab", cloud = false, missed = 3, counts = counts - Piece.Contacts), {}, {}, {}) }; compose.onNodeWithText("It's on Galaxy Tab now.").assertIsDisplayed(); shoot("emergency-made-there")
        compose.onNodeWithText("Not in it: Contacts").assertExists(); compose.onNodeWithText("3 files couldn't be read and aren't in it").assertExists()
    }

    /** The page shows what's going on by itself: one that stands still, then the one that's just been made. */
    @Test fun thePageFollowsTheFile() {
        EmergencyBook.update(compose.activity) { it.copy(making = making, last = small.copy(id = "old", at = now - 86_400_000L * 30)) }
        page("page") { EmergencyPage(null, {}, {}) }; compose.waitForIdle()
        compose.onNodeWithText("It stands still").assertIsDisplayed()
        compose.runOnUiThread { Emergency.setForTest(null); EmergencyBook.update(compose.activity) { it.copy(making = null, last = made) } }
        compose.waitForIdle(); compose.onNodeWithText("It's ready").assertIsDisplayed()
        tap("Make a second one"); compose.waitForIdle(); compose.onNodeWithText("What goes in").assertIsDisplayed(); compose.onNodeWithText("The last one").assertIsDisplayed()
    }

    private val phone = OldPhone("a1b2", "Galaxy A54", now, pieces = counts.mapValues { Coming(it.value) }, folders = listOf(OldFolder("", "", 3, 9_000), OldFolder("Documents", "Documents", 97, 210_000_000), OldFolder("Download", "Download", 312, 1_900_000_000), OldFolder("WhatsApp", "Android/media/com.whatsapp/WhatsApp", 2840, 4_300_000_000)), file = true, photoBytes = 38_000_000_000)
    private fun plan(match: EmergencyNotes.Match = EmergencyNotes.Match.Same, newer: Long = 0, health: Health = Health(emptyList(), emptyList(), emptySet(), true), lost: Map<Piece, Int> = emptyMap(), whole: Boolean = true) = Plan("t", phone, now, whole, health, EmergencyNotes.Answer(match, newer), lost, 0)

    @Test fun openingOne() {
        page("open") { OpenPage(SwitchState(), {}, {}, {}) }; shoot("emergency-open")
        page("unlock") { QeftoPage { UnlockCard(true, "", false, {}, {}) } }; shoot("emergency-unlock")
        tap("Use my recovery key"); compose.onAllNodes(hasSetTextAction())[0].performTextInput("K7QM-3FDA-K7QM-3FDA-K7QM-3FDA-K7QM-3FDA"); tap("Open"); compose.onNodeWithText("That recovery key has a typo. It's 32 letters and digits.").assertExists(); shoot("emergency-unlock-key")
        page("own") { QeftoPage { UnlockCard(false, "That isn't it. Nothing is locked; try again.", false, {}, {}) } }; shoot("emergency-unlock-own"); assertTrue(compose.onAllNodesWithText("Use my recovery key").fetchSemanticsNodes().isEmpty())
        page("plan") { OfferPage(phone, false, {}, {}, {}, {}, file = plan()) }; shoot("emergency-plan")
        for (no in listOf("Start a new copy", "Not now")) assertTrue(compose.onAllNodesWithText(no).fetchSemanticsNodes().isEmpty())
        tap("What comes back"); shoot("emergency-plan-choose"); compose.onNodeWithText("Files in no folder").assertExists()
        page("hurt") { OfferPage(phone, true, {}, {}, {}, {}, file = plan(newer = now + 3 * 86_400_000L, health = Health(emptyList(), listOf(3), setOf(1), true), lost = mapOf(Piece.Photos to 12, Piece.Folders to 1))) }; shoot("emergency-plan-hurt")
    }

    @Test fun whatTheCheckSays() {
        fun says(p: Plan) = EmergencyCheck.says(p)
        assertEquals(Mark.Safe to "This is the file you made that day. Nothing is missing.", says(plan()))
        assertEquals(Mark.Safe to "Complete. It can't be compared with your cloud right now.", says(plan(EmergencyNotes.Match.Unknown)))
        assertEquals(Mark.Not to "Piece 3 is damaged or was changed", says(plan(health = Health(emptyList(), listOf(3), setOf(1), true))))
        assertEquals("Lost: 12 photos, 1 file, Contacts. The rest can come back.", EmergencyCheck.lost(plan(health = Health(emptyList(), listOf(3), setOf(1), true), lost = linkedMapOf(Piece.Photos to 12, Piece.Folders to 1, Piece.Contacts to 1))))
        assertEquals("Nothing of it is lost.", EmergencyCheck.lost(plan(health = Health(emptyList(), listOf(3), emptySet(), true))))
        assertEquals(Mark.Not to "2 pieces are missing", says(plan(health = Health(listOf(1, 2), listOf(3), setOf(1), true))))
        assertEquals(Mark.Not, says(plan(whole = false)).first); assertEquals(Mark.Not, says(plan(health = Health(emptyList(), emptyList(), emptySet(), false))).first); assertEquals(Mark.Not, says(plan(EmergencyNotes.Match.Other)).first)
    }

    private val going = RestoreState("a1b2", "Galaxy A54", began = now, touched = now, pick = counts.keys, counts = counts, file = "{\"kind\":\"tree\",\"at\":\"content://com.android.externalstorage.documents/tree/1234-ABCD%3A\"}")
    private fun done(vararg p: Piece) = p.associateWith { Tally(counts.getValue(it), back = counts.getValue(it)) }

    @Test fun itComesBackFromTheFile() {
        compose.mainClock.autoAdvance = false
        Restore.setForTest(Restore.Going(Piece.Photos, 2100, 8214, bytes = 28_000_000_000)); page("run") { BringingPage(going.copy(done = done(Piece.Contacts, Piece.Calls, Piece.Apps)), {}, {}) }; compose.mainClock.advanceTimeBy(1_600); draw("emergency-back-run")
        compose.onNodeWithText("28 GB to go. Leave the drive plugged in.").assertIsDisplayed()
        Restore.setForTest(Restore.Going(Piece.Photos, 2100, 8214, bytes = 28_000_000_000, paused = true, why = Emergency.GONE)); compose.mainClock.advanceTimeBy(1_600); draw("emergency-back-gone")
        compose.onNodeWithText("The drive isn't there. Plug it in again, and it goes on where it was.").assertIsDisplayed()
        Restore.setForTest(Restore.Going(Piece.Photos, 2100, 8214, bytes = 28_000_000_000)); page("zip") { BringingPage(going.copy(file = "{\"kind\":\"zip\",\"at\":\"/x.zip\"}"), {}, {}) }; compose.mainClock.advanceTimeBy(1_600)
        compose.onNodeWithText("28 GB to go. You can use the phone meanwhile.").assertIsDisplayed()
        Restore.setForTest(null); compose.mainClock.autoAdvance = true
        page("end") { BackPage(going.copy(finished = now, done = done(*counts.keys.toTypedArray())), {}, {}, emptyList()) }; shoot("emergency-back-end")
    }

    /** Where it's found: Home while Telegram is slow or not there, Settings, the Restore tab, and while one is being made. */
    @Test fun theWaysToIt() {
        var opened = ""
        page("slow") { HomePage(slow, SwitchState("a", "Galaxy A54", 1), {}, { opened = it }) }; shoot("emergency-home-slow"); tap("Real emergency?"); assertEquals("emergency", opened)
        opened = ""; page("none") { HomePage(Known(Facts(now, telegram = false)), SwitchState(), {}, { opened = it }) }; shoot("emergency-home-none"); tap("Make an emergency file instead"); assertEquals("emergency", opened)
        EmergencyBook.update(compose.activity) { it.copy(making = making) }; Emergency.setForTest(Emergency.Going(false, false, 12_000_000_000, 46_000_000_000))
        page("row") { HomePage(slow, SwitchState("a", "Galaxy A54", 1), {}, {}) }; compose.onNodeWithText("Writing, 26%").assertExists(); shoot("emergency-home-making")
        EmergencyBook.update(compose.activity) { it.copy(making = null, last = made) }
        page("settings") { SwitchSettingsPage(SwitchState("a", "Galaxy A54", 1), {}, { opened = it }) }; compose.onNodeWithText("SanDisk USB drive", substring = true).assertExists(); shoot("emergency-settings")
        page("tab") { RestoreTab(emptyList(), null, SwitchState(), RestoreState(), {}, { opened = it }) }; shoot("emergency-tab"); tap("Open an emergency file"); assertEquals("open-file", opened)
    }

    @Test fun inEveryThemeAndInBangla() {
        cloud(); QeftoLang.set(compose.activity, Lang.Bangla)
        page("bn") { ChoosePage(slow, null, {}, {}, {}, weigh) }; shoot("emergency-bn-choose")
        page("bnmade") { MadePage(made, {}, {}, {}) }; shoot("emergency-bn-made")
        page("bnplan") { OfferPage(phone, false, {}, {}, {}, {}, file = plan()) }; shoot("emergency-bn-plan")
        page("bnopen") { OpenPage(SwitchState(), {}, {}, {}) }; shoot("emergency-bn-open")
        page("bnmaking") { MakingPage(making, Emergency.Going(false, false, 12_400_000_000, 46_000_000_000, true, EmergencyException.Why.Gone)) {} }; shoot("emergency-bn-gone")
        QeftoLang.set(compose.activity, Lang.English)
        for (key in listOf("light", "cobalt", "murano")) { compose.runOnUiThread { look = key }; page("$key-made") { MadePage(made, {}, {}, {}) }; shoot("emergency-made-$key"); page("$key-choose") { ChoosePage(slow, null, {}, {}, {}, weigh) }; shoot("emergency-choose-$key") }
    }

    @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.5f) @Test fun largeTextOnASmallPhone() {
        cloud()
        page("choose") { ChoosePage(slow, null, {}, {}, {}, weigh) }; shoot("emergency-large-choose"); compose.onNodeWithText("Where to").performScrollTo(); shoot("emergency-large-where")
        page("made") { MadePage(made, {}, {}, {}) }; shoot("emergency-large-made")
        page("making") { MakingPage(making, Emergency.Going(false, false, 12_400_000_000, 46_000_000_000, true, EmergencyException.Why.Gone)) {} }; shoot("emergency-large-gone")
    }
    @Config(qualifiers = "w320dp-h568dp-xhdpi") @Test fun theSmallestPhone() {
        cloud()
        page("choose") { ChoosePage(slow, null, {}, {}, {}, weigh) }; shoot("emergency-smallest-choose")
        page("plan") { OfferPage(phone, false, {}, {}, {}, {}, file = plan()) }; shoot("emergency-smallest-plan")
        page("home") { HomePage(slow, SwitchState("a", "Galaxy A54", 1), {}, {}) }; shoot("emergency-smallest-home")
    }

    @Test fun onlyWhatsOffThisPhoneIsSafe() {
        for (w in Where.entries) assertEquals(w == Where.Usb || w == Where.Card || w == Where.Device, made.copy(where = w).safe)
        assertFalse(made.copy(where = Where.Device, arrived = false).safe)
    }
}
