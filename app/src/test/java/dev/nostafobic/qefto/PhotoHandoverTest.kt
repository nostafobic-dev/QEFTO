package dev.nostafobic.qefto

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.qeftoField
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

/**
 * N-456: a photo opens and closes in 330 ms (a spring took up to 550). From the moment it closes the page below has the
 * finger, and the photo on its way back is the one that was closed, wherever that finger goes. Pictures: 300-photo-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class PhotoHandoverTest {
    init { System.setProperty("robolectric.pixelCopyRenderMode", "hardware") }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val state = ImageViewerState()
    private lateinit var touch: MediaGridTouch
    private lateinit var grid: LazyGridState
    private val taps = mutableListOf<String>()

    private fun solid(color: Int, w: Int = 300, h: Int = 300): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun page(count: Int = 60) {
        val tiles = (0 until count).map { i -> GridTile("p$i", 0, false, "IMG_$i.jpg") { solid(0xFF2E7D32.toInt()) } }
        val padding = PaddingValues(start = 16.dp, end = 16.dp, top = 200.dp, bottom = 96.dp)
        compose.setContent {
            CompositionLocalProvider(LocalImageViewer provides state) {
                QeftoTheme(dark = false) {
                    Box(Modifier.fillMaxSize().qeftoField()) {
                        grid = rememberLazyGridState()
                        touch = rememberMediaGridTouch(grid, rememberCoroutineScope(), padding)
                        LazyVerticalGrid(GridCells.Fixed(3), Modifier.mediaGridTouch(touch, mutableStateListOf(), { false }, {}, { tile, _ -> taps += tile.key }, 0f,
                            compose.activity.window.decorView), state = grid, contentPadding = padding,
                            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            mediaTiles(MediaGroups.of(tiles, grouped = false), selecting = false, selected = mutableStateListOf(), touch = touch, tap = {}, hold = {})
                        }
                        ImageViewer(state)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Photos in turn blue and red, so that one in another's place is seen. */
    private fun open(at: Int, w: Int = 300, h: Int = 300) {
        state.show((0 until 60).map { i -> ViewerItem("p$i", "IMG_$i.jpg", 1_750_000_000_000, load = { solid(if (i % 2 == 0) 0xFF1565C0.toInt() else 0xFFC62828.toInt(), w, h) }, share = {}) }, at,
            boundsOf = { touch.boundsOf(it) })
        compose.waitForIdle()
        assertEquals("p$at", state.showing)
    }

    private fun screen(name: String? = null): Bitmap {
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { root.draw(Canvas(bitmap)) }
        if (name != null) File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }.let { f -> File(f, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return bitmap
    }
    private fun blue(p: Int): Boolean { val r = (p shr 16) and 0xFF; val b = p and 0xFF; return b > r + 60 }
    private fun red(p: Int): Boolean { val r = (p shr 16) and 0xFF; val b = p and 0xFF; val g = (p shr 8) and 0xFF; return r > b + 80 && r > g + 80 }
    private fun Bitmap.any(test: (Int) -> Boolean): Rect? {
        val line = IntArray(width); var box: Rect? = null
        for (y in 0 until height step 6) { getPixels(line, 0, width, 0, y, width, 1); for (x in line.indices step 6) if (test(line[x])) { val p = Offset(x.toFloat(), y.toFloat())
            box = box?.let { Rect(minOf(it.left, p.x), minOf(it.top, p.y), maxOf(it.right, p.x), maxOf(it.bottom, p.y)) } ?: Rect(p, p) } }
        return box
    }
    private fun back() { compose.mainClock.autoAdvance = false; compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }

    @Test fun aPhotoOpensAndClosesInAThirdOfASecond() {
        page()
        compose.mainClock.autoAdvance = false
        state.show((0 until 3).map { i -> ViewerItem("p$i", "IMG_$i.jpg", 0, load = { solid(0xFF1565C0.toInt()) }) }, 0, boundsOf = { touch.boundsOf(it) })
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        var waited = 0
        while (state.showing == null && waited < 800) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle(); waited += 16 }
        compose.mainClock.advanceTimeBy(VIEWER_MS + 32L)
        assertEquals("grown to its full width", 1f, screen().any(::blue)!!.width / compose.activity.window.decorView.width, 0.02f)
        back()
        var took = 0
        while (state.showing != null && took < 800) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle(); took += 16 }
        assertTrue("it took $took ms", took in 250..VIEWER_MS + 32)
        assertNull("nothing of it is left", screen().any(::blue))
    }

    @Test fun whileItClosesThePageHasTheFinger() {
        page(); open(0); back()
        compose.mainClock.advanceTimeBy(64)
        assertEquals("still on its way", "p0", state.showing)
        // A tap on another photo opens that one: the next tap never waits for the last photo.
        val other = touch.boundsOf("p7")!!
        compose.onRoot().performTouchInput { click(other.center) }
        compose.mainClock.advanceTimeBy(400)
        assertEquals(listOf("p7"), taps)
    }

    @Test fun aSwipeWhileItClosesScrollsThePageAndThePhotoFollowsItsTile() {
        page(); open(3); back()
        compose.mainClock.advanceTimeBy(48)
        assertTrue("the red one is on its way", screen().any(::red) != null)
        val before = touch.boundsOf("p3")!!
        compose.onRoot().performTouchInput { down(Offset(centerX, height * 0.8f)) }
        for (i in 1..12) {
            compose.onRoot().performTouchInput { moveBy(Offset(if (i < 4) -30f else 0f, -22f)) }
            compose.mainClock.advanceTimeBy(16)
            val now = screen(if (i == 8) "300-photo-closing" else null)
            assertNull("step $i: no swipe puts another photo in its place", now.any(::blue))
        }
        val tile = touch.boundsOf("p3")!!
        assertTrue("the page moved: ${before.top} to ${tile.top}", tile.top < before.top - 60f)
        compose.mainClock.advanceTimeBy(32)
        // (One sixth of a tile for what's left of the way.)
        screen().any(::red)?.let { assertEquals("it lands where its tile is now", touch.boundsOf("p3")!!.center.y, it.center.y, tile.height / 6f) }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_000)
        assertNull(state.showing)
    }

    @Test fun closedHalfwayThroughASwipeTheOneThatLandsIsTheOneThatWasThere() {
        page(); open(3)
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(center); repeat(6) { moveBy(Offset(-40f, 0f)) } }
        compose.mainClock.advanceTimeBy(32)
        assertTrue("both are on screen", screen().let { it.any(::red) != null && it.any(::blue) != null })
        back()
        compose.mainClock.advanceTimeBy(270)
        val last = screen()
        assertNull("the other one faded", last.any(::blue))
        last.any(::red)?.let { assertEquals(touch.boundsOf("p3")!!.center.x, it.center.x, 30f) }
        compose.mainClock.advanceTimeBy(200)
        assertNull(state.showing)
    }

    /** What the date and the name stand on: never on the picture. */
    @Test fun theBarsStandAboveAndBelowAScreenshotAndLeaveItTheScreenWhenTheyGo() {
        page(); open(4, w = 1080, h = 2400)
        val title = compose.onNodeWithText("IMG_4.jpg").fetchSemanticsNode().boundsInRoot
        val share = compose.onNodeWithText("Share").fetchSemanticsNode().boundsInRoot
        val with = screen("300-photo-bars").any(::blue)!!
        assertTrue("the picture at $with, the name at $title", with.top >= title.bottom)
        assertTrue("the picture at $with, Share at $share", with.bottom <= share.top)
        compose.onRoot().performTouchInput { click(center) }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        val alone = screen("300-photo-alone").any(::blue)!!
        assertEquals("alone it has the whole screen", compose.activity.window.decorView.height.toFloat(), alone.height, 24f)
    }

    /** One that lies between the bars anyway doesn't move when they come and go. */
    @Test fun anOrdinaryPhotoStaysWhereItIs() {
        page(); open(4, w = 1200, h = 1600)
        val with = screen().any(::blue)!!
        compose.onRoot().performTouchInput { click(center) }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        assertEquals(with, screen().any(::blue)!!)
    }
}
