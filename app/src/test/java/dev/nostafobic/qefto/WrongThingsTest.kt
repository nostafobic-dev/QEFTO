package dev.nostafobic.qefto

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.qeftoField
import dev.nostafobic.qefto.files.PhoneFile
import dev.nostafobic.qefto.files.PhoneFiles
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.KindState
import dev.nostafobic.qefto.phonecopy.RestoreState
import dev.nostafobic.qefto.phonecopy.RestoreTab
import dev.nostafobic.qefto.phonecopy.SwitchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** N-456: copied links, pictures Qefto can't draw, and rows with nothing behind them. Pictures: 300-wrong-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class WrongThingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun shoot(name: String) {
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val whole = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { root.draw(Canvas(whole)) }
        File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }.let { File(it, "$name.png") }.outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ---- Copied links ------------------------------------------------------------------------------------------------------------

    @Test fun onlyLinksWithSomethingToDownloadAreOffered() {
        fun offers(link: String, before: List<String> = emptyList()) = CopiedLinks.offers(link, before)
        for (yes in listOf("https://www.youtube.com/watch?v=abc", "https://youtu.be/abc", "https://m.youtube.com/shorts/abc", "https://www.instagram.com/reel/abc/", "https://vm.tiktok.com/abc/",
            "https://x.com/a/status/1", "https://old.reddit.com/r/a/comments/b", "https://vimeo.com/1", "https://artist.bandcamp.com/track/a", "https://SoundCloud.com/a/b",
            "https://example.org/files/talk.mp4", "https://cdn.example.org/a/live.M3U8?token=1")) assertTrue(yes, offers(yes))
        for (no in listOf("https://example.org/news/1", "https://shop.example.com/item?id=4", "https://github.com/a/b/releases", "https://docs.example.com/a.pdf",
            // A name that only ends like one, a front page, and no link at all.
            "https://notyoutube.com/watch?v=1", "https://netflix.com/title/1", "https://youtube.com.example.org/watch", "https://www.youtube.com/", "https://x.com", "not a link")) assertFalse(no, offers(no))
        // Something came from there before.
        assertTrue(offers("https://www.example.org/clip/2", listOf("https://example.org/clip/1")))
        assertFalse(offers("https://example.com/clip/2", listOf("https://example.org/clip/1")))
    }

    // ---- Pictures Qefto can't draw -------------------------------------------------------------------------------------------------

    private fun file(name: String) = PhoneFile("/x/$name", name, 10, 1, false)

    @Test fun whichPicturesNeedAnotherApp() {
        for (n in listOf("a.jpg", "a.PNG", "a.webp", "a.heic", "a.gif")) { assertTrue(n, file(n).drawn); assertEquals(n, "", foreign(file(n))) }
        assertFalse(file("logo.svg").drawn); assertEquals("SVG", foreign(file("logo.SVG")))
        assertFalse(PhoneFiles.drawn("no ending", "image/svg+xml"))
        // Not a picture: nothing is said of it.
        assertEquals("", foreign(file("a.pdf")))
    }

    @Test fun aTileSaysItsPictureOpensElsewhere() {
        val tiles = listOf(GridTile("a", 0, false, "logo.svg", foreign = "SVG") { null }, GridTile("b", 0, false, "IMG_1.jpg") { Bitmap.createBitmap(90, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2E7D32.toInt()) } },
            GridTile("c", 0, false, "broken.jpg") { null })
        compose.setContent { QeftoTheme { Box(Modifier.fillMaxSize().qeftoField()) {
            val grid = rememberLazyGridState()
            val touch = rememberMediaGridTouch(grid, rememberCoroutineScope(), androidx.compose.foundation.layout.PaddingValues(16.dp))
            LazyVerticalGrid(GridCells.Fixed(3), state = grid, contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
                mediaTiles(MediaGroups.of(tiles, grouped = false), selecting = false, selected = mutableStateListOf(), touch = touch, tap = {}, hold = {})
            }
        } } }
        compose.onNodeWithText("SVG", useUnmergedTree = true).assertExists()
        assertEquals("only on the one it's true of", 1, compose.onAllNodesWithText("Opens in another app", useUnmergedTree = true).fetchSemanticsNodes().size)
        shoot("300-wrong-svg")
    }

    @Test fun openingItAsksWhichApp() {
        openElsewhere(compose.activity, android.net.Uri.parse("content://x/logo.svg"), "logo.svg")
        val asked = shadowOf(compose.activity.application).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_CHOOSER, asked.action)
        @Suppress("DEPRECATION") val inner = asked.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals("image/svg+xml", inner.type)
    }

    // ---- Nothing there yet ---------------------------------------------------------------------------------------------------------

    @Test fun rowsWithNothingBehindThemLeadNowhere() {
        val opened = mutableListOf<String>()
        var book by androidx.compose.runtime.mutableStateOf(SwitchState("a1b2", "Galaxy A54", 1))
        compose.setContent { QeftoTheme { Box(Modifier.fillMaxSize().qeftoField()) { RestoreTab(emptyList(), null, book, RestoreState(), { opened += it.name }, { opened += it }) } } }
        assertEquals("contacts and calls", 2, compose.onAllNodesWithText("None yet", useUnmergedTree = true).fetchSemanticsNodes().size)
        for (n in listOf("0 copies", "0 saved", "0 kept")) assertEquals(n, 0, compose.onAllNodesWithText(n, useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithText("Deleted calls").assertIsNotEnabled()
        assertEquals(0, compose.onAllNodes(hasText("Deleted calls") and hasClickAction()).fetchSemanticsNodes().size)
        shoot("300-wrong-none")
        // As soon as there is something it opens.
        compose.runOnUiThread { book = book.copy(kinds = mapOf(CopyKind.Calls to KindState(1, 452, "s"))) }
        compose.onNodeWithText("452 kept", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Deleted calls").performClick(); compose.waitForIdle()
        assertEquals(1, opened.size)
        shoot("300-wrong-some")
    }
}
