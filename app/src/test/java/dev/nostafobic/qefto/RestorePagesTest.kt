package dev.nostafobic.qefto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.Lang
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.QeftoLang
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.ToastState
import dev.nostafobic.qefto.design.qeftoBackdrop
import dev.nostafobic.qefto.phonecopy.AppEntry
import dev.nostafobic.qefto.phonecopy.AppsBack
import dev.nostafobic.qefto.phonecopy.BackPage
import dev.nostafobic.qefto.phonecopy.BringingPage
import dev.nostafobic.qefto.phonecopy.Coming
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.HomePage
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.NotHere
import dev.nostafobic.qefto.phonecopy.NotHereSheet
import dev.nostafobic.qefto.phonecopy.OfferPage
import dev.nostafobic.qefto.phonecopy.OldFolder
import dev.nostafobic.qefto.phonecopy.OldPhone
import dev.nostafobic.qefto.phonecopy.OldPhones
import dev.nostafobic.qefto.phonecopy.PhoneSheet
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.Restore
import dev.nostafobic.qefto.phonecopy.RestoreBook
import dev.nostafobic.qefto.phonecopy.RestoreState
import dev.nostafobic.qefto.phonecopy.RestoreTab
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.SwitchState
import dev.nostafobic.qefto.phonecopy.Tally
import dev.nostafobic.qefto.phonecopy.closed
import dev.nostafobic.qefto.phonecopy.filled
import dev.nostafobic.qefto.ui.shell.LocalPagePadding
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** 3.0.0 (docs/v3/06-restore.md): a phone coming back, as it looks. Pictures: app/build/screenshots/restore-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class RestorePagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var look by mutableStateOf("jade")
    private var name by mutableStateOf("")
    private var content by mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})
    private val now = System.currentTimeMillis()
    private val day = 86_400_000L

    @After fun end() { AppsBack.setForTest(null); Restore.setForTest(null); OldPhones.setForTest(null); RestoreBook.resetForTest(compose.activity); SwitchBook.resetForTest(compose.activity); QeftoLang.set(compose.activity, Lang.English) }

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
                CompositionLocalProvider(LocalPagePadding provides PaddingValues(16.dp, 40.dp, 16.dp, 90.dp), LocalToast provides ToastState()) { key(name) { content() } }
            } }
        }
    }

    private fun icon(letter: String, colour: Int): ByteArray = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { b -> Canvas(b).apply {
            drawRoundRect(0f, 0f, 96f, 96f, 24f, 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour })
            drawText(letter, 48f, 66f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = 52f; textAlign = Paint.Align.CENTER; isFakeBoldText = true })
        } }.compress(Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()
    private val apps = listOf("Signal" to 0xFF3B45FD, "WhatsApp" to 0xFF1FA855, "Spotify" to 0xFF12833C, "F-Droid" to 0xFF1560A8, "Maps" to 0xFF1A8A45, "Firefox" to 0xFFC4441C, "Duolingo" to 0xFF3F8F01, "PayPal" to 0xFF003087)
        .map { (n, c) -> AppEntry("org.made." + n.lowercase(), n, "1.0", 1, "com.android.vending", icon = icon(n.take(1), c.toInt())) }

    private val full = mapOf(Piece.Photos to 8214, Piece.Contacts to 318, Piece.Calls to 452, Piece.Folders to 5, Piece.Apps to 42)
    private val folders = listOf(OldFolder("Camera", "DCIM/Camera", 0, 0), OldFolder("Documents", "Documents", 97, 210_000_000), OldFolder("Download", "Download", 312, 1_900_000_000), OldFolder("WhatsApp", "Android/media/com.whatsapp/WhatsApp", 2840, 4_300_000_000))
    private val old = OldPhone("a1b2", "Galaxy A54", now - 7 * 3_600_000L, pieces = full.mapValues { Coming(it.value) }, folders = folders)
    private val split = old.copy(pieces = mapOf(Piece.Photos to Coming(8214), Piece.Folders to Coming(5)) + listOf(Piece.Contacts, Piece.Calls, Piece.Apps).associateWith { Coming(0, "@second") }, missing = listOf("@second"))
    private val going = RestoreState("a1b2", "Galaxy A54", began = now, touched = now, pick = full.keys, counts = full)
    private fun done(vararg p: Piece) = p.associateWith { Tally(full.getValue(it), back = full.getValue(it)) }

    @Test fun theOffer() {
        page("offer") { OfferPage(old, false, {}, {}, {}, later = {}) }; shoot("restore-offer")
        compose.onNodeWithText("Bring it back").performClick(); shoot("restore-same")
        page("split") { OfferPage(split, false, {}, {}, {}, later = {}) }; shoot("restore-offer-split")
        compose.onNodeWithText("Go on without it").performClick(); shoot("restore-without")
        page("messages") { OfferPage(old.copy(pieces = old.pieces + (Piece.Messages to Coming(1204))), true, {}, {}, {}, back = {}) }; shoot("restore-offer-here")
        page("newer") { OfferPage(old.copy(needs = 9), false, {}, {}, {}, later = {}) }; shoot("restore-offer-newer")
        compose.onNodeWithText("Bring it back").assertDoesNotExist()
        page("choose") { OfferPage(old, false, {}, {}, {}, later = {}) }; compose.onNodeWithText("What comes back").performClick(); shoot("restore-choose")
        page("new") { OfferPage(old, false, {}, {}, {}, later = {}) }; compose.onNodeWithText("Start a new copy").performClick(); shoot("restore-new")
        compose.onNodeWithText("Delete the old one and start clean").performClick(); compose.onNodeWithText("Start").performClick(); shoot("restore-drop")
        compose.onNodeWithText("Delete it then").assertIsDisplayed()
        page("later") { HomePage(Known(Facts(now, setUp = false)), SwitchState(), {}, {}, waits = old) }; shoot("restore-later")
        page("bn") { OfferPage(old, false, {}, {}, {}, later = {}) }; QeftoLang.set(compose.activity, Lang.Bangla); shoot("restore-offer-bn")
        for (key in listOf("light", "murano")) { compose.runOnIdle { look = key }; shoot("restore-offer-bn-$key") }
    }

    /** The flight never stands still while it runs, so the clock is turned by hand. */
    @Test fun thePhoneFillsUp() {
        compose.mainClock.autoAdvance = false
        fun frame(key: String, s: RestoreState, g: Restore.Going?, apps: AppsBack.Going? = null, ms: Long = 1_600) {
            Restore.setForTest(g, this.apps, listOf("F", "র", "S", "M", "N", "A", "K")); AppsBack.setForTest(apps)
            page(key) { BringingPage(s, {}, {}) }
            compose.mainClock.advanceTimeBy(ms)
            // The apps' pictures are read beside the page; then a little more of the flight.
            if (apps != null) { Thread.sleep(400); compose.mainClock.advanceTimeBy(1_200) }
            draw("restore-run-$key")
        }
        frame("contacts", going.copy(done = done(Piece.Photos)), Restore.Going(Piece.Contacts, 190, 318))
        frame("calls", going.copy(done = done(Piece.Photos, Piece.Contacts)), Restore.Going(Piece.Calls, 300, 452))
        val at = apps.mapIndexed { i, a -> AppsBack.One(a, AppsBack.Way.Store("com.android.vending"), if (i < 2) AppsBack.At.Here else AppsBack.At.Waiting) }
        frame("apps", going.copy(done = done(Piece.Photos, Piece.Contacts, Piece.Calls)), Restore.Going(Piece.Apps, 15, 42), AppsBack.Going(at, 2))
        frame("folders", going.copy(done = done(Piece.Photos, Piece.Contacts, Piece.Calls) + (Piece.Apps to Tally(42, 38, failed = 4))), Restore.Going(Piece.Folders, 120, 3249, bytes = 5_900_000_000))
        frame("paused", going.copy(done = done(Piece.Photos, Piece.Contacts)), Restore.Going(Piece.Calls, 300, 452, paused = true, why = Restore.AWAY))
        frame("stopped", going.copy(done = done(Piece.Photos, Piece.Contacts)), null)
        frame("files", going.copy(done = done(Piece.Photos, Piece.Contacts, Piece.Calls, Piece.Apps)), Restore.Going(Piece.Folders, 0, 3249, paused = true, why = Restore.FILES))
        QeftoLang.set(compose.activity, Lang.Bangla); frame("bn", going.copy(done = done(Piece.Photos, Piece.Contacts, Piece.Calls)), Restore.Going(Piece.Apps, 15, 42), AppsBack.Going(at, 2, paused = true, permission = true))
        QeftoLang.set(compose.activity, Lang.English)
        for (key in listOf("light", "cobalt")) { compose.runOnUiThread { look = key }; frame(key, going.copy(done = done(Piece.Photos)), Restore.Going(Piece.Contacts, 190, 318)) }
    }

    private val back = going.copy(finished = now, done = done(Piece.Photos, Piece.Calls, Piece.Folders) + (Piece.Contacts to Tally(318, back = 6, left = 312)) + (Piece.Apps to Tally(42, back = 38, failed = 4)))
    private val missing = listOf(NotHere(apps[3], AppsBack.DAMAGED, null), NotHere(apps[2], AppsBack.NOT_YET, null), NotHere(apps[6], AppsBack.NO_WAY, null), NotHere(apps[7], AppsBack.SKIPPED, null))

    @Test fun whatsLeftForYou() {
        page("end") { BackPage(back, {}, {}, missing) }; shoot("restore-end")
        compose.onNodeWithText("Keyboard and launcher").performScrollTo(); shoot("restore-end-below")
        page("good") { BackPage(back.copy(done = done(*full.keys.toTypedArray())), {}, {}, emptyList()) }; shoot("restore-end-good")
        page("split") { BackPage(going.copy(finished = now, pick = setOf(Piece.Photos, Piece.Folders), counts = mapOf(Piece.Photos to 8214, Piece.Folders to 5), where = mapOf(Piece.Contacts to "@second", Piece.Calls to "@second", Piece.Apps to "@second"), done = done(Piece.Photos) + (Piece.Folders to Tally(3249, back = 3000, failed = 249))), {}, {}, emptyList()) }; shoot("restore-end-split")
        page("no") { BackPage(back.copy(done = back.done + (Piece.Calls to Tally(452, failed = 452, why = Restore.NO))), {}, {}, missing) }; shoot("restore-end-no")
        page("missing") { NotHereSheet(missing, { _, _ -> }) {} }; shoot("restore-missing")
        QeftoLang.set(compose.activity, Lang.Bangla); page("endbn") { BackPage(back, {}, {}, missing) }; shoot("restore-end-bn")
    }

    @Test fun theTab() {
        val two = listOf(old, old.copy(id = "c3d4", label = "Redmi Note 9", last = now - 120 * day))
        page("tab") { RestoreTab(two, null, SwitchState("a1b2", "Galaxy A54", 1), RestoreState(), {}, {}) }; shoot("restore-tab")
        page("going") { RestoreTab(two, null, SwitchState(), going, {}, {}) }; shoot("restore-tab-going")
        page("none") { RestoreTab(emptyList(), null, SwitchState(), RestoreState(), {}, {}) }; shoot("restore-tab-none")
        page("mine") { PhoneSheet(old, true, {}, {}, {}) {} }; shoot("restore-sheet-mine")
        page("other") { PhoneSheet(two[1], false, {}, {}, {}) {} }; shoot("restore-sheet-other")
        QeftoLang.set(compose.activity, Lang.Bangla); page("tabbn") { RestoreTab(two, null, SwitchState("a1b2", "Galaxy A54", 1), RestoreState(), {}, {}) }; shoot("restore-tab-bn")
    }

    @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.5f) @Test fun largeTextOnASmallPhone() {
        running("restore-large-run")
        page("offer") { OfferPage(old, false, {}, {}, {}, later = {}) }; shoot("restore-large-offer")
        page("end") { BackPage(back, {}, {}, missing) }; shoot("restore-large-end")
    }
    @Config(qualifiers = "w320dp-h568dp-xhdpi") @Test fun theSmallestPhone() {
        running("restore-smallest-run")
        page("offer") { OfferPage(old, false, {}, {}, {}, later = {}) }; shoot("restore-smallest-offer")
    }
    /** One moment of the flight; then the clock goes by itself again. */
    private fun running(name: String) {
        compose.mainClock.autoAdvance = false; Restore.setForTest(Restore.Going(Piece.Contacts, 190, 318), apps, listOf("F", "S", "M"))
        page("run") { BringingPage(going.copy(done = done(Piece.Photos)), {}, {}) }; compose.mainClock.advanceTimeBy(1_600); draw(name)
        Restore.setForTest(null); compose.mainClock.autoAdvance = true
    }

    /** The case closes only when everything the copy has is here, and a tile is never full while something is missing. */
    @Test fun neverFullTooSoon() {
        assertEquals(1f, closed(back.copy(done = done(*full.keys.toTypedArray()))), 0f); assertTrue(closed(back) < 1f); assertTrue(closed(going) == 0f)
        assertEquals(0.97f, filled(Piece.Apps, back.copy(done = mapOf(Piece.Apps to Tally(1000, back = 999, failed = 1))), null), 0f); assertEquals(0f, filled(Piece.Calls, going, Restore.Going(Piece.Contacts, 318, 318)), 0f)
        assertTrue(filled(Piece.Contacts, going, Restore.Going(Piece.Contacts, 318, 318)) < 1f)
        assertTrue("in another account: open", closed(back.copy(done = done(Piece.Photos), counts = mapOf(Piece.Photos to 8214), where = mapOf(Piece.Apps to "@b"))) < 1f)
    }
}
