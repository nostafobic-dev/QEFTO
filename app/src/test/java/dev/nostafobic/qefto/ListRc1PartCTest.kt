package dev.nostafobic.qefto

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.IconActs
import dev.nostafobic.qefto.design.IconStyle
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.PhosphorIcons
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.RoundTick
import dev.nostafobic.qefto.design.ToastState
import dev.nostafobic.qefto.design.ToggleRow
import dev.nostafobic.qefto.design.TransferMeter
import dev.nostafobic.qefto.design.contrastRatio
import dev.nostafobic.qefto.design.drawAct
import dev.nostafobic.qefto.phonecopy.ChoosePage
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.Hold
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.Weigh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 3.0.0-rc2, part 3 (N-455): ticks that are written, buttons that answer, and the smaller things of the list. Pictures: `rc2-*.png`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ListRc1PartCTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var look by mutableStateOf("jade")

    private fun page(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalToast provides ToastState()) { QeftoTheme(look = QeftoLooks.of(look)) { Box(Modifier.fillMaxSize().background(QeftoColors.Background)) { content() } } }
    }

    private fun shot(name: String? = null): Bitmap {
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { root.draw(Canvas(bitmap)) }
        if (name != null) File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }.let { File(it, "$name.png") }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bitmap
    }
    private fun differ(a: Bitmap, b: Bitmap): Int { var n = 0; for (y in 0 until a.height step 2) for (x in 0 until a.width step 2) if (a.getPixel(x, y) != b.getPixel(x, y)) n++; return n }

    private val acting = listOf(R.drawable.ic_cloud_upload, R.drawable.ic_backup, R.drawable.ic_download, R.drawable.ic_share, R.drawable.ic_reset, R.drawable.ic_trash, R.drawable.ic_lock, R.drawable.ic_key,
        R.drawable.ic_shield, R.drawable.ic_check, R.drawable.ic_star, R.drawable.ic_link, R.drawable.ic_hub, R.drawable.ic_stop, R.drawable.ic_play, R.drawable.ic_close, R.drawable.ic_apps)

    @Test fun everyIconActsAndEndsAsItBegan() {
        var style by mutableStateOf(IconStyle.Light)
        var at by mutableStateOf<Float?>(null)
        val steps = listOf(0f, 0.12f, 0.25f, 0.4f, 0.55f, 0.7f, 0.85f, 1f)
        page {
            Column(Modifier.padding(16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                acting.forEach { icon -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { steps.forEach { p ->
                    val painter = painterResource(PhosphorIcons.of(icon, style)); val tint = QeftoColors.White
                    Box(Modifier.size(32.dp).drawBehind { drawAct(painter, IconActs.of(icon, style), IconActs.part(icon, style), at ?: p, tint, style == IconStyle.Light) })
                } } }
            }
        }
        for (s in IconStyle.entries) { compose.runOnIdle { style = s; at = null }; shot("rc2-acts-${s.key}") }
        compose.runOnIdle { style = IconStyle.Light; at = 1f }
        val rest = shot()
        compose.runOnIdle { at = 0.3f }
        assertTrue("something moves", differ(rest, shot()) > 2_000)
        compose.runOnIdle { at = 1f }
        assertEquals("and ends as it began", 0, differ(rest, shot()))
    }

    @Test fun aButtonSinksItsIconActsAndItsWordsTakeTurns() {
        compose.mainClock.autoAdvance = false
        var going by mutableStateOf(false)
        page { Column(Modifier.padding(16.dp, 60.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassButton(if (going) "Pause" else "Start the copy", { going = !going }, Modifier.testTag("turn"), icon = if (going) R.drawable.ic_pause else R.drawable.ic_play)
            GlassButton("Delete", {}, Modifier.testTag("delete"), icon = R.drawable.ic_trash)
        } }
        fun step(ms: Long) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
        step(300)
        val rest = shot("rc2-button-rest")
        compose.onNodeWithTag("delete").performTouchInput { down(center) }; step(150)
        assertTrue("it goes down", differ(rest, shot("rc2-button-held")) > 100)
        compose.onNodeWithTag("delete").performTouchInput { up() }; step(240)
        assertTrue("its lid is open", differ(rest, shot("rc2-button-lid")) > 20)
        step(1_500)
        assertEquals("and everything is as before", 0, differ(rest, shot()))
        val wide = compose.onNodeWithTag("turn").fetchSemanticsNode().size.width
        compose.onNodeWithTag("turn").performTouchInput { down(center); up() }; step(32); step(96); shot("rc2-button-turning")
        compose.onNodeWithText("Pause").assertExists()
        assertEquals("the word that leaves isn't read out", 0, compose.onAllNodesWithText("Start the copy").fetchSemanticsNodes().size)
        val between = compose.onNodeWithTag("turn").fetchSemanticsNode().size.width
        step(1_500)
        val narrow = compose.onNodeWithTag("turn").fetchSemanticsNode().size.width
        assertTrue("$wide $between $narrow: it takes its new width on the way", narrow < wide && between in narrow..wide)
    }

    @Test fun ticksStandAtTheEndOfARowAndAreWritten() {
        compose.mainClock.autoAdvance = false
        var choosing by mutableStateOf(false); var on by mutableStateOf(false)
        page { Column(Modifier.padding(16.dp, 60.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassPanel(contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                ExplorerRow("Holiday in Cox's Bazar 2026, the whole week.mp4", "1.2 GB · 18 Dec", R.drawable.ic_video, folder = false, selecting = choosing, selected = on, onClick = { on = !on })
                ExplorerRow("Rent agreement.pdf", "2 MB · 3 Dec", R.drawable.ic_doc, folder = false, selecting = choosing, selected = false, onClick = {})
            }
            VideoTile("Birthday", "176 MB", null, Modifier.fillMaxWidth(0.5f), resolution = "1080p", corner = "12:04", selected = if (choosing) on else null, onClick = {}, onHold = {})
            RoundTick(if (on) ToggleableState.On else ToggleableState.Off, Modifier.testTag("tick"))
        } }
        fun step(ms: Long) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
        fun now(change: () -> Unit) { compose.runOnUiThread { change(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }; step(16) }
        step(1_000); val none = shot("rc2-ticks-none")
        // Held: choosing begins with this one, and its tick is written too.
        now { choosing = true; on = true }; step(120); shot("rc2-ticks-first"); step(1_000); now { on = false }; step(1_000)
        val off = shot("rc2-ticks-off")
        assertTrue("each has a ring now", differ(none, off) > 50)
        now { on = true }; step(150); val half = shot("rc2-ticks-half"); step(1_000); val whole = shot("rc2-ticks-on")
        assertTrue("it comes", differ(off, half) > 50); assertTrue("and is written after that", differ(half, whole) > 20)
        now { on = false }; step(1_000); assertEquals(0, differ(off, shot()))
        now { choosing = false }; step(1_000); assertEquals("as if nothing was", 0, differ(none, shot()))
    }

    /** Off, the switch's track has an edge that can be seen on its card: 3 to 1, as for everything that has to be found. */
    @Test fun aSwitchThatsOffCanBeSeenInEveryTheme() {
        for (one in QeftoLooks.all) assertTrue("${one.key}: ${contrastRatio(one.palette.muted, one.palette.surface)}", contrastRatio(one.palette.muted, one.palette.surface) >= 3f)
        page { Column(Modifier.padding(16.dp, 60.dp)) { GlassPanel { ToggleRow("Only on Wi-Fi", "Also counts for folder backup.", false, {}); ToggleRow("Only while charging", null, true, {}) } } }
        for (one in listOf("jade", "light", "cobalt")) { compose.runOnIdle { look = one }; shot("rc2-switch-$one") }
    }

    /** Telegram sends in bursts while it limits someone: the last seconds say nothing, the last minute does. */
    @Test fun howLongItTakesIsSaidFromAWholeMinuteWhileItsLimited() {
        val held = TransferMeter.held(); val usual = TransferMeter()
        var sent = 0L
        for (s in 0..58) { if (s % 10 < 2) sent += 5_000_000; held.add(s * 1_000L, sent); usual.add(s * 1_000L, sent); if (s < 8) assertNull("$s", held.rate) }
        assertEquals("a megabyte a second", 1_000_000f, held.rate!!, 200_000f)
        assertTrue("the usual one is far off: ${usual.rate}", kotlin.math.abs(usual.rate!! - 1_000_000f) > 400_000f)
        assertEquals("Telegram is limiting the speed · about 3 min left", limitedWords("about 3 min left")); assertEquals("Telegram is limiting the speed", limitedWords(null))
    }

    @Test fun theLastDownloadsStandBelowTheLink() {
        val played = ArrayList<Int>()
        val items = listOf("Birthday in Sylhet.mp4" to "video/mp4", "Morning song.mp3" to "audio/mpeg", "A very long name of a talk about the sea and the weather.mp4" to "video/mp4").mapIndexed { i, (name, mime) ->
            LibraryItem(android.net.Uri.parse("content://x/$i"), name, mime, 176_000_000L / (i + 1), System.currentTimeMillis() - i * 7_200_000L, "Qefto") }
        page { dev.nostafobic.qefto.ui.shell.QeftoLazyPage { recentDownloads(items) { played += it } } }
        compose.onNodeWithText("Last downloads").assertIsDisplayed()
        compose.onNodeWithText("Morning song").performClick(); compose.waitForIdle()
        assertEquals(listOf(1), played)
        for (one in listOf("jade", "light")) { compose.runOnIdle { look = one }; shot("rc2-recent-$one") }
    }

    /** What the page says about Telegram comes once and stays: it changed while it was being read. */
    @Test fun theEmergencyPageSaysItOnce() {
        val slow = Known(Facts(System.currentTimeMillis(), hold = Hold.Slow))
        var known by mutableStateOf<Known?>(null)
        compose.mainClock.autoAdvance = false
        page { ChoosePage(known, null, {}, {}, {}, Weigh(18_000_000, 51_000_000_000)) }
        fun has(words: String) = compose.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty()
        val usual = "A full copy you can hold in your hand, without Telegram."; val busy = "Telegram is slow now. A USB drive needs minutes."
        compose.mainClock.advanceTimeBy(300); compose.waitForIdle()
        assertTrue("nothing yet", !has(usual) && !has(busy))
        fun now(change: () -> Unit) = compose.runOnUiThread { change(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        now { known = slow }; compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        assertTrue(has(busy)); shot("rc2-emergency-page")
        now { known = Known(Facts(System.currentTimeMillis())) }; compose.mainClock.advanceTimeBy(5_000); compose.waitForIdle()
        assertTrue("it stays while it's read", has(busy) && !has(usual))
    }

    @Test fun aPhoneCanHaveAName() {
        val context = compose.activity
        SwitchBook.resetForTest(context); SwitchBook.setUp(context, emptySet())
        val model = SwitchBook.phoneLabel()
        assertEquals(model, SwitchBook.get(context).label)
        SwitchBook.rename(context, "  Mum's/old\nphone  "); assertEquals("Mum's old phone", SwitchBook.get(context).label)
        SwitchBook.rename(context, "x".repeat(90)); assertEquals(40, SwitchBook.get(context).label.length)
        SwitchBook.rename(context, "Mum's"); assertEquals("a new copy keeps it: it's the same phone", "Mum's", SwitchBook.startClean(context, drop = false).label)
        SwitchBook.rename(context, "   "); assertEquals("without one it's the model's again", model, SwitchBook.get(context).label)
        SwitchBook.resetForTest(context)
    }
}
