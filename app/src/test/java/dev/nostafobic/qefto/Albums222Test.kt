package dev.nostafobic.qefto

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.photos.Faces
import dev.nostafobic.qefto.photos.Kind
import dev.nostafobic.qefto.photos.PhotoAlbums
import dev.nostafobic.qefto.photos.PhotoEyes
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 2.2.2: the first time photos are sorted on the phone, the albums fill in while it goes, as the page says. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
class Albums222Test {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()
    private val context get() = compose.activity

    /** Every picture is food; it stops before the [HELD]th until [go] opens. */
    private class HeldEyes(val go: CountDownLatch) : PhotoEyes {
        val seen = AtomicInteger()
        override fun kinds(picture: Bitmap): FloatArray {
            if (seen.incrementAndGet() == HELD) go.await(30, TimeUnit.SECONDS)
            return FloatArray(Kind.entries.size).also { it[Kind.Food.ordinal] = 0.95f }
        }
        override fun faces(picture: Bitmap) = Faces.None
        override fun close() = Unit
    }

    private val go = CountDownLatch(1)

    @Before fun fresh() {
        PhotoAlbums.reset()
        PhotoAlbums.sealer = { _ -> { bytes: ByteArray -> String(bytes) } to { text: String -> text.toByteArray() } }
        File(context.filesDir, "photos").deleteRecursively()
        context.getSharedPreferences(PhotoAlbums.PREFS, 0).edit().clear().commit()
        warmPictureDecoding(context.cacheDir)
        FakeMedia.rows.clear()
        Robolectric.buildContentProvider(FakeMedia::class.java).create("media")
        val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val now = System.currentTimeMillis()
        for (i in 1..PHOTOS) {
            val file = temp.newFile("IMG_%04d.jpg".format(i))
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            FakeMedia.rows += FakeMedia.Row(file, "image/jpeg", now - i * 60_000L)
        }
    }

    @After fun done() {
        go.countDown()
        PhotoAlbums.phone.job?.cancel()
        PhotoAlbums.reset()
        FakeMedia.rows.clear()
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun comes(text: String, seconds: Int = 10): Boolean {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
            if (shows(text)) return true
            Thread.sleep(20)
        }
        return false
    }

    @Test fun theFirstSortingFillsTheAlbumsAsItGoes() {
        val eyes = HeldEyes(go)
        PhotoAlbums.eyes = { eyes }
        compose.setContent { QeftoTheme { PhoneAlbums(hidden = false, open = {}, onBack = {}) } }
        assertTrue("nothing is sorted before it's asked for", comes("Sort photos"))
        compose.onNodeWithText("Sort photos").performClick()
        assertTrue("it says how far it is", comes("Sorting photos"))
        assertTrue("the album is there while the rest is still being sorted", comes("Food & drinks"))
        assertTrue("and it is still sorting", PhotoAlbums.phone.work.value is PhotoAlbums.Work.Sorting)
        go.countDown()
        assertTrue("then it says how many albums there are", comes("1 album"))
        assertTrue("the album stays", shows("Food & drinks"))
    }

    private companion object {
        const val PHOTOS = 40
        /** After the first round of albums (24 photos), before the end. */
        const val HELD = 30
    }
}
