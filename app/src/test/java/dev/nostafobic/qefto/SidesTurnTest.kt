package dev.nostafobic.qefto

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.GlassQuality
import dev.nostafobic.qefto.design.GlassStyle
import dev.nostafobic.qefto.design.Lang
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoLang
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoMark
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.ToastState
import dev.nostafobic.qefto.design.qeftoBackdrop
import dev.nostafobic.qefto.ui.shell.LocalPagePadding
import dev.nostafobic.qefto.ui.shell.Side
import dev.nostafobic.qefto.ui.shell.SidePlaces
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * 3.0.0 (docs/v3/14-fifth-side.md): a piece of the open logo with one more side on its back. Resting on it turns it, letting
 * go sooner picks the side in front as always, sliding off takes it back; Your sides changes what's where. Pictures:
 * app/build/screenshots/turn-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class SidesTurnTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var side by mutableStateOf(Side.Media)
    private var places by mutableStateOf(SidePlaces.Default)
    private var look by mutableStateOf("jade")
    private var screen = IntSize.Zero
    private var picks = 0
    private var arranged = 0
    private val state = SidesMenuState()
    private val density get() = compose.activity.resources.displayMetrics.density

    @After fun english() = QeftoLang.set(compose.activity, Lang.English)

    private fun shoot(name: String): Bitmap {
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val whole = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { root.draw(android.graphics.Canvas(whole)) }
        val folder = File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return whole
    }

    private fun menu() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look), glass = GlassStyle(quality = GlassQuality.Backdrop)) {
                Box(Modifier.fillMaxSize().onSizeChanged { screen = it }) {
                    Box(Modifier.fillMaxSize().sidesFrame(state, true).qeftoBackdrop()) { QeftoText(side.title, Modifier.padding(20.dp, 40.dp), style = Qefto.type.headline) }
                    SidesMenu(state, side, places, arrange = { arranged++ }) { side = it; picks++ }
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
    }

    private fun logo() = Rect(Offset(24f * density, 44f * density), Size(32f * density, 32f * density))

    /** Where piece [k] is once the menu is open, [out] units further out than its middle. */
    private fun piece(k: Int, out: Float = 0f): Offset {
        val big = minOf(screen.width, screen.height) * 0.62f
        val c = QeftoMark.centroids[QeftoMark.clockwise[k]]
        return Offset(screen.width / 2f, screen.height * 0.45f) + (c + (c - Offset(50f, 50f)) * 0.17f + sideEdges[k].out * out - Offset(50f, 50f)) * (big / 100f)
    }

    private var at = Offset.Zero
    private var time = 0L

    /** The holding finger at [to], a frame later. */
    private fun move(to: Offset) {
        at = to; time += 16
        compose.runOnIdle { state.move(to, time) }
        compose.mainClock.advanceTimeBy(16)
    }

    private fun slide(to: Offset, ms: Int = 160) { val from = at; val n = ms / 16; for (i in 1..n) move(from + (to - from) * (i / n.toFloat())) }

    /** Still, with a fingertip's tremble. */
    private fun rest(ms: Int) { val here = at; for (i in 0 until ms / 16) move(here + Offset(if (i % 2 == 0) 1.2f else -0.8f, if (i % 3 == 0) 0.9f else -1.1f)); at = here }

    private fun hold(start: Side = Side.Media) {
        compose.runOnIdle { side = start; picks = 0 }
        compose.mainClock.advanceTimeBy(32)
        time = 1_000; at = logo().center
        compose.runOnIdle { state.track.clear(); state.anchor = logo(); state.move(at, time); state.open = true }
        rest(400)
    }

    private fun letGo(after: Long = 8) { compose.runOnIdle { state.lift(time + after) }; compose.mainClock.advanceTimeBy(1_600); compose.waitForIdle() }

    private val cloud = Side.Cloud.ordinal

    // ---- The model -----------------------------------------------------------------------------------------------------

    @Test fun everySideIsSomewhereOnce() {
        val p = SidePlaces.Default
        assertEquals("media,hub,cloud/switch,files", p.key)
        assertEquals("the logo marks Cloud's piece on Switch too", p.piece(Side.Cloud), p.piece(Side.Switch))
        val turned = p.turnedOver(cloud)
        assertEquals("media,hub,switch/cloud,files", turned.key)
        assertEquals("nothing to turn", p, p.turnedOver(0))
        val moved = turned.behind(0, Side.Cloud)
        assertEquals("media/cloud,hub,switch,files", moved.key)
        assertEquals("two change places", "files/cloud,hub,switch,media", moved.inFront(0, Side.Files).key)
        assertEquals("one from a back to the front", "media,cloud,switch/hub,files", turned.inFront(1, Side.Cloud).key)
        var any = p
        val dice = kotlin.random.Random(7)
        repeat(300) {
            val k = dice.nextInt(4); val s = Side.entries[dice.nextInt(Side.entries.size)]
            any = when (dice.nextInt(3)) { 0 -> any.turnedOver(k); 1 -> any.inFront(k, s); else -> any.behind(k, s) }
            assertEquals("every side once in ${any.key}", Side.entries.toList(), (any.front + any.back.filterNotNull()).sortedBy { it.ordinal })
            assertEquals("saved and read again", any, SidePlaces.read(any.key))
        }
        for (broken in listOf(null, "", "media,hub,cloud,files", "media,media,cloud/switch,files", "a,b,c,d", "media,hub,cloud/switch/files,files")) assertEquals("$broken", p, SidePlaces.read(broken))
    }

    /** What was turned over is turned over after a restart too. */
    @Test fun whereTheSidesAreIsKept() {
        fun store(): GrabStore { GrabStore::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null); return GrabStore.get(compose.activity) }
        val turned = SidePlaces.Default.turnedOver(cloud)
        store().setPreferences { it.copy(sides = turned.key) }
        assertEquals(turned, SidePlaces.read(store().settings.value.sides))
        store().setPreferences { it.copy(sides = "") }
        assertEquals(SidePlaces.Default, SidePlaces.read(store().settings.value.sides))
    }

    @Test fun theTurnKeepsItsEdgeAndEndsAsItBegan() {
        for (k in 0..3) {
            val c = QeftoMark.centroids[QeftoMark.clockwise[k]]; val out = sideEdges[k].out; val along = Offset(-out.y, out.x)
            for (d in listOf(0f, 34f, 89f, 120f, 180f)) {
                val p = turned(turnMatrix(out, c, d), c + along * 20f)
                assertTrue("what's on the edge's own line stays ($k, $d): $p", (p - (c + along * 20f)).getDistance() < 0.01f)
            }
            val flat = turned(turnMatrix(out, c, 90f), c + out * 15f)
            assertTrue("seen from the side it's a line", abs((flat - c).let { it.x * out.x + it.y * out.y }) < 0.01f)
            val over = turned(turnMatrix(out, c, 180f), c + out * 15f)
            assertTrue("turned over, the outside is inside", (over - (c - out * 15f)).getDistance() < 0.01f)
            val lean = turned(turnMatrix(out, c, 34f), c + out * 15f) - c
            val near = turned(turnMatrix(out, c, 34f), c - out * 15f) - c
            assertTrue("the outer edge leaves the eye, so it's the smaller side", lean.getDistance() < near.getDistance())
        }
    }

    @Test fun aFlickIsFastAndOutwardsAndNotStopped() {
        val out = Offset(0f, 1f)
        fun track(step: Float, ms: Long, n: Int = 6) = FingerTrack().apply { for (i in 0 until n) add(Offset(0f, i * step), i * ms) }
        assertTrue(track(12f, 16).flicked(out, 82, 1f))
        assertTrue("slow", !track(3f, 16).flicked(out, 82, 1f))
        assertTrue("inwards", !track(-12f, 16).flicked(out, 82, 1f))
        assertTrue("it had stopped", !track(12f, 16).flicked(out, 240, 1f))
        assertTrue("a phone with more pixels per dp", !track(12f, 16).flicked(out, 82, 3f))
        assertTrue(!FingerTrack().flicked(out, 0, 1f))
        assertTrue(swipedOut(Offset(-5f, 40f), 200, out, 28f))
        assertTrue("along the edge, on its way to another side", !swipedOut(Offset(40f, 5f), 200, out, 28f))
        assertTrue("too slow", !swipedOut(Offset(0f, 40f), 400, out, 28f))
    }

    // ---- The finger that holds the logo --------------------------------------------------------------------------------

    /** The doubt about this design: someone who stays on Cloud a little lands in Switch. Before it's ready, letting go is Cloud, always. */
    @Test fun lettingGoBeforeItsReadyIsAlwaysTheSideInFront() {
        menu()
        for (ms in listOf(0, 64, 128, 192, 240)) {
            hold(); slide(piece(cloud)); rest(ms); letGo()
            assertEquals("rested $ms ms on Cloud", Side.Cloud, side)
            assertEquals(1, picks)
        }
        // And every other side as ever, however long the finger stays: they have nothing on their back.
        for (target in listOf(Side.Hub, Side.Files)) { hold(); slide(piece(target.ordinal)); rest(1_200); letGo(); assertEquals(target, side) }
    }

    @Test fun restingOnItTurnsItOver() {
        menu()
        for (ms in listOf(400, 1_400)) {
            hold(); slide(piece(cloud)); rest(ms)
            compose.onNodeWithText("Let go to turn it over").assertIsDisplayed()
            letGo()
            assertEquals("rested $ms ms", Side.Switch, side)
            assertEquals(1, picks)
            assertTrue("the menu is gone", !state.visible)
        }
        // From Switch, the piece's front is Cloud, as it says.
        hold(Side.Switch); slide(piece(cloud)); letGo()
        assertEquals(Side.Cloud, side)
    }

    @Test fun theWordsSayWhereLettingGoLeads() {
        menu()
        hold()
        compose.onNodeWithText("Choose a side").assertIsDisplayed()
        slide(piece(cloud))
        compose.onNodeWithText("Keep holding for Switch").assertIsDisplayed()
        rest(760)
        compose.onNodeWithText("Let go to turn it over").assertIsDisplayed()
        slide(piece(0))
        compose.onNodeWithText("Let go to open it").assertIsDisplayed()
        letGo()
        assertEquals("sliding on takes it back", Side.Media, side)
        // Off every piece: nothing happens, and the menu stays for a tap.
        hold(Side.Hub); slide(piece(cloud)); rest(760); slide(Offset(screen.width / 2f, screen.height * 0.8f))
        compose.onNodeWithText("Choose a side").assertIsDisplayed()
        rest(200); letGo()
        assertEquals(Side.Hub, side); assertEquals(0, picks); assertTrue(state.open)
    }

    @Test fun aFingerPassingOverItNeverTurnsIt() {
        menu()
        // From Files to Hub across Cloud, slowly, and back and forth on Cloud without ever resting.
        hold(); slide(piece(Side.Files.ordinal)); slide(piece(cloud), 300); slide(piece(Side.Hub.ordinal), 300); letGo()
        assertEquals(Side.Hub, side)
        hold(); slide(piece(cloud))
        repeat(6) { slide(piece(cloud) + Offset(-14f * density, 0f), 96); slide(piece(cloud) + Offset(14f * density, 0f), 96) }
        letGo()
        assertEquals("a finger that keeps moving hasn't rested", Side.Cloud, side)
    }

    @Test fun aFlickOutwardsTurnsAPieceThatHasBegunToGrow() {
        menu()
        hold(); slide(piece(cloud)); rest(190)
        val far = sideEdges[cloud].out * (70f * density)
        for (i in 1..4) move(piece(cloud) + far * (i / 4f))
        letGo()
        assertEquals(Side.Switch, side)
    }

    /** N-455: someone rested for two seconds, moved a little, and landed in Cloud. */
    @Test fun aPieceThatsReadyStaysSoUntilTheFingerLeavesIt() {
        menu()
        hold(); slide(piece(cloud)); rest(700)
        slide(piece(cloud) + Offset(-20f * density, 4f * density), 64); slide(piece(cloud) + Offset(18f * density, 0f), 64)
        compose.onNodeWithText("Let go to turn it over").assertIsDisplayed()
        letGo()
        assertEquals("moved on it", Side.Switch, side)
        hold(); slide(piece(cloud)); rest(700)
        slide(compose.onNodeWithContentDescription("Switch, on the back of Cloud").fetchSemanticsNode().boundsInRoot.center); slide(piece(cloud), 64)
        letGo()
        assertEquals("over its second name and back", Side.Switch, side)
        hold(); slide(piece(cloud)); rest(700); slide(piece(0)); rest(240); slide(piece(cloud)); rest(64); letGo()
        assertEquals("left it, and came back: from the start", Side.Cloud, side)
    }

    /** How long the logo is held is Qefto's own, unless someone needs longer and told Android so. */
    @Test fun theHoldIsShortUnlessAndroidsIsSetLonger() {
        assertEquals(220L, sidesHold(400)); assertEquals(220L, sidesHold(500)); assertEquals(1_000L, sidesHold(1_000)); assertEquals(1_500L, sidesHold(1_500))
    }

    @Test fun slidingOntoTheSecondNameTurnsItAtOnce() {
        menu()
        hold()
        val name = compose.onNodeWithContentDescription("Switch, on the back of Cloud").fetchSemanticsNode().boundsInRoot.center
        slide(name); rest(48)
        compose.onNodeWithText("On the back of Cloud").assertIsDisplayed()
        letGo()
        assertEquals(Side.Switch, side)
    }

    @Test fun theButtonAtTheTopOpensYourSides() {
        menu()
        hold()
        slide(compose.onNodeWithContentDescription("Your sides").fetchSemanticsNode().boundsInRoot.center); rest(48)
        compose.onNodeWithText("Choose which four are in front").assertIsDisplayed()
        letGo()
        assertEquals(1, arranged); assertEquals(0, picks); assertTrue(!state.visible)
    }

    // ---- The open menu, tapped ----------------------------------------------------------------------------------------

    private fun opened(start: Side = Side.Media) { hold(start); letGo(); compose.mainClock.advanceTimeBy(300); assertTrue(state.open); picks = 0 }

    @Test fun inTheOpenMenuATapPicksAndAHoldOrASwipeTurns() {
        menu()
        opened()
        compose.onRoot().performTouchInput { down(piece(cloud)); advanceEventTime(60); up() }
        compose.mainClock.advanceTimeBy(1_600); compose.waitForIdle()
        assertEquals("a tap", Side.Cloud, side)
        opened()
        compose.onRoot().performTouchInput { down(piece(cloud)) }
        compose.mainClock.advanceTimeBy(900)
        compose.onRoot().performTouchInput { advanceEventTime(900); up() }
        compose.mainClock.advanceTimeBy(1_600); compose.waitForIdle()
        assertEquals("held", Side.Switch, side)
        opened()
        compose.onRoot().performTouchInput { down(piece(cloud)); for (i in 1..5) moveTo(piece(cloud) + sideEdges[cloud].out * (i * 10f * density), 16); up() }
        compose.mainClock.advanceTimeBy(1_600); compose.waitForIdle()
        assertEquals("swiped outwards", Side.Switch, side)
        opened()
        compose.onNodeWithContentDescription("Switch, on the back of Cloud").performClick()
        compose.mainClock.advanceTimeBy(1_600); compose.waitForIdle()
        assertEquals("its second name", Side.Switch, side)
        // On Switch already: it turns to where you are, and folds.
        opened(Side.Switch)
        compose.onNodeWithContentDescription("Switch, current side").performClick()
        compose.mainClock.advanceTimeBy(1_600); compose.waitForIdle()
        assertEquals(Side.Switch, side); assertTrue(!state.visible)
    }

    @Test fun aMovedBackTurnsWhereItIsNow() {
        places = SidePlaces.read("media/cloud,hub,switch,files")
        menu()
        hold(Side.Hub); slide(piece(0)); rest(760)
        compose.onNodeWithText("Let go to turn it over").assertIsDisplayed()
        letGo()
        assertEquals(Side.Cloud, side)
        hold(Side.Hub); slide(piece(cloud)); rest(900); letGo()
        assertEquals("Switch is in front there, with nothing behind", Side.Switch, side)
    }

    // ---- Pictures ------------------------------------------------------------------------------------------------------

    /** N-456: the new side's logo popped in once the piece had grown. */
    @Test fun theLogoComesWithItsPage() {
        menu(); hold()
        assertTrue("the menu has it", state.hidden)
        slide(piece(1)); rest(120)
        compose.runOnIdle { state.lift(time + 8) }
        var frames = 0
        repeat(120) {
            compose.mainClock.advanceTimeBy(16)
            compose.runOnIdle { if (side == Side.Media) assertTrue("frame $it: still the menu's", state.hidden) else { frames++; assertFalse("frame $it: gone again", state.hidden) } }
        }
        assertTrue("the side changed: $frames", frames > 30)
        hold(side); assertTrue("held again, the menu has it again", state.hidden)
    }

    @Test fun lookAtTheTurn() {
        menu()
        for (key in listOf("jade", "light", "murano", "dark")) {
            compose.runOnIdle { look = key }
            hold(); shoot("turn-$key-open")
            slide(piece(cloud)); rest(100); shoot("turn-$key-on")
            rest(760); shoot("turn-$key-ready")
            compose.runOnIdle { state.lift(time + 8) }
            if (key == "jade" || key == "light") { var gone = 0; for (t in listOf(150, 260, 340, 430, 560, 700, 820, 960)) { compose.mainClock.advanceTimeBy((t - gone).toLong()); gone = t; shoot("turn-$key-$t") } }
            compose.mainClock.advanceTimeBy(1_600); compose.waitForIdle()
        }
        QeftoLang.set(compose.activity, Lang.Bangla)
        compose.runOnIdle { look = "jade" }
        hold(); slide(piece(cloud)); rest(760); shoot("turn-bn-ready"); letGo()
    }

    @Config(qualifiers = "w320dp-h568dp-xhdpi") @Test fun lookAtASmallPhone() { menu(); hold(); slide(piece(cloud)); rest(760); shoot("turn-small-ready"); letGo() }
    @Config(qualifiers = "w891dp-h411dp-xxhdpi") @Test fun lookAtAPhoneOnItsSide() { menu(); hold(); slide(piece(cloud)); rest(760); shoot("turn-wide-ready"); letGo() }

    private fun page() {
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look)) {
                Box(Modifier.fillMaxSize().qeftoBackdrop()) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalPagePadding provides androidx.compose.foundation.layout.PaddingValues(16.dp, 48.dp)) { SidesPage(places, { places = it }, {}) }
                }
            }
        }
    }

    @Test fun yourSidesChangesWhatIsWhere() {
        page()
        shoot("turn-page")
        compose.onNodeWithText("Turn it over").performClick(); compose.waitForIdle()
        assertEquals("media,hub,switch/cloud,files", places.key)
        compose.onNodeWithContentDescription("Media").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Cloud is on the back of Switch").assertIsDisplayed()
        compose.onNodeWithText("Put it here").performClick(); compose.waitForIdle()
        assertEquals("media/cloud,hub,switch,files", places.key)
        shoot("turn-page-moved")
        compose.onNodeWithText("In front").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Which side is in front?").assertIsDisplayed()
        compose.onNodeWithText("Files").performClick(); compose.waitForIdle()
        assertEquals("files/cloud,hub,switch,media", places.key)
    }

    @Test fun lookAtYourSides() {
        for (key in listOf("light", "espresso")) { look = key; if (key == "light") page() else compose.runOnIdle { look = key }; compose.waitForIdle(); shoot("turn-page-$key") }
        QeftoLang.set(compose.activity, Lang.Bangla); compose.waitForIdle(); shoot("turn-page-bn")
    }
}
