package dev.nostafobic.qefto

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.nostafobic.qefto.cloud.UploadJournals
import dev.nostafobic.qefto.cloud.UploadParts
import dev.nostafobic.qefto.cloud.UploadResume
import dev.nostafobic.qefto.design.QeftoTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.io.File
import java.io.RandomAccessFile

/**
 * 3.0.0 part 1, points 3 to 6: when uploads get smaller parts, the space files really take, whose background settings a phone
 * has, and the ambient light where the picture can't be read. Notices and time limits: [RunningNoticesTest]; the parts
 * themselves: [Rc15Test].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class Fixes300Test {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = compose.activity
    private val blocks = StorageTidy.blocks

    @After fun reset() { StorageTidy.blocks = blocks }

    // ---- 3: smaller parts once Qefto was ended in the middle of an upload ------------------------------------------

    @Test fun partsGetSmallerOnceAnEarlierQeftoWasEndedInAnUpload() {
        val now = System.currentTimeMillis()
        fun entry(updated: Long, size: Long = 2L shl 30, encrypted: Boolean = true) = UploadJournals.Entry(File("x.json"), "t", "cloud", "uri:a",
            UploadResume("f", "p", "Film.mp4", encrypted, null, null, size, 512L shl 20, emptyList()), updated)
        UploadParts.cutOff(context, entry(now + 1_000), started = now)
        assertNull("this Qefto's own upload, tried again", UploadParts.small(context))
        UploadParts.cutOff(context, entry(now - 1_000, size = 5_000_000), started = now)
        assertNull("a small file loses nothing", UploadParts.small(context))
        UploadParts.cutOff(context, entry(now - 1_000, encrypted = false), started = now)
        assertNull("files that aren't encrypted go up whole, so Telegram shows them as one", UploadParts.small(context))
        UploadParts.cutOff(context, entry(now - 1_000), started = now)
        assertEquals(128L shl 20, UploadParts.small(context))
    }

    // ---- 4: the space files really take ---------------------------------------------------------------------------

    private fun run(vararg command: String) = ProcessBuilder(*command).start().inputStream.bufferedReader().readText().trim()

    @Test fun aFileWithALongEmptyStretchCountsWhatItTakes() {
        val dir = File(context.cacheDir, "tdlib-like").apply { mkdirs() }
        val sparse = File(dir, "video.part")
        RandomAccessFile(sparse, "rw").use { f ->
            f.write(ByteArray(1 shl 20) { 1 }); f.seek(600L shl 20); f.write(ByteArray(1 shl 20) { 2 })
        }
        File(dir, "whole.bin").writeBytes(ByteArray(3 shl 20) { 3 })
        assertEquals(601L shl 20, sparse.length())
        // The computer's own count of blocks, as Android gives it on a phone.
        StorageTidy.blocks = { path -> run("stat", "-c", "%b", path).toLong() }
        assertTrue("${StorageTidy.taken(sparse)}", StorageTidy.taken(sparse) in (2L shl 20)..(3L shl 20))
        val system = run("du", "-s", "--block-size=1", dir.path).substringBefore('\t').toLong()
        assertEquals("as the system counts the folder", system, StorageTidy.takenIn(dir))
        assertEquals(system, StorageTidy.sweepWork(dir.parentFile!!.let { File(it, "work").apply { mkdirs(); dir.renameTo(File(this, "old")) } }, System.currentTimeMillis() + 1_000))
        assertEquals("nothing there takes nothing", 0L, StorageTidy.takenIn(File(dir, "gone")))
    }

    @Test fun whereThePhoneDoesntSayItsLengthCounts() {
        val file = File(context.cacheDir, "a.bin").apply { writeBytes(ByteArray(5_000)) }
        StorageTidy.blocks = { null }
        assertEquals(5_000L, StorageTidy.taken(file))
    }

    // ---- 5: whose settings this phone has -------------------------------------------------------------------------

    @Test fun theSettingsOnThePhoneCountBeforeItsName() {
        fun here(named: PhoneMaker, vararg apps: String) = PhoneMaker.here(named) { it in apps }
        assertEquals(PhoneMaker.Xiaomi, here(PhoneMaker.Xiaomi, "com.miui.securitycenter"))
        assertEquals("a Xiaomi with an OPPO system", PhoneMaker.Oppo, here(PhoneMaker.Xiaomi, "com.oplus.battery"))
        assertEquals("the three that share one keep their own name", PhoneMaker.OnePlus, here(PhoneMaker.OnePlus, "com.oplus.battery"))
        assertEquals(PhoneMaker.Realme, here(PhoneMaker.Realme, "com.coloros.safecenter"))
        assertEquals("a custom system: Android's own", PhoneMaker.Other, here(PhoneMaker.Xiaomi))
        assertEquals("a Pixel", PhoneMaker.Other, here(PhoneMaker.Other))
        assertEquals("an older Honor", PhoneMaker.Honor, here(PhoneMaker.Honor, "com.huawei.systemmanager"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        PhoneMaker.entries.flatMap { it.apps }.forEach { assertTrue("Qefto may look for $it", "<package android:name=\"$it\" />" in manifest) }
    }

    @Test fun onlyTheSystemsOwnAppsSaySo() {
        ShadowBuild.setManufacturer("Xiaomi"); ShadowBuild.setBrand("Redmi")
        fun install(app: String, system: Boolean) = shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = app; applicationInfo = ApplicationInfo().apply { packageName = app; flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0 }
        })
        assertEquals(PhoneMaker.Xiaomi, PhoneMaker.named())
        install("com.transsion.phonemaster", system = false)
        assertEquals("an app someone installed says nothing", PhoneMaker.Other, PhoneMaker.current(context))
        install("com.oplus.battery", system = true)
        assertEquals(PhoneMaker.Oppo, PhoneMaker.current(context))
    }

    // ---- 6: a picture that can't be read --------------------------------------------------------------------------

    @Test fun theAmbientLightStopsAskingForAPictureItCantRead() {
        var asked = 0
        var at = 0L
        var readable = false
        val key = androidx.compose.runtime.mutableIntStateOf(0)
        val actions = object : PlayerActions by NoActions {
            override fun frame(maxWidth: Int, done: (Bitmap?) -> Unit) { asked++; done(if (readable) Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFCC4020.toInt()) } else null) }
        }
        lateinit var light: AmbientLight
        compose.mainClock.autoAdvance = false
        compose.setContent { QeftoTheme { light = rememberAmbientLight(true, key.intValue, actions, { true }, { at }); AmbientGlow(light, 16f / 9, { 1f }, Modifier.fillMaxSize()) } }
        fun seconds(n: Int, moving: Boolean) = repeat(n) { if (moving) at += 1_000; compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle() }
        // Still loading: there's no picture yet, and that's no failure.
        seconds(20, moving = false)
        assertTrue("$asked", asked >= 15)
        val loading = asked
        seconds(30, moving = true)
        assertEquals("five tries once it plays, then no more", AMBIENT_TRIES, asked - loading)
        assertEquals("and no light stays behind", 0f, light.level.value)
        // The next video gets its own tries, and one that can be read goes on for as long as it plays.
        readable = true; key.intValue = 1
        seconds(20, moving = true)
        val half = asked
        assertTrue("$half", half - loading - AMBIENT_TRIES > AMBIENT_TRIES)
        seconds(20, moving = true)
        assertTrue("$asked", asked - half > AMBIENT_TRIES)
        assertEquals(1f, light.level.value)
    }

    private object NoActions : PlayerActions {
        override fun playPause() {}
        override fun seekTo(ms: Long) {}
        override fun skip(ms: Long) {}
        override fun next() {}
        override fun previous() {}
        override fun jump(index: Int) {}
        override fun cycleRepeat() {}
        override fun toggleShuffle() {}
        override fun setSpeed(speed: Float) {}
        override fun setSleep(minutes: Int) {}
        override fun pip() {}
        override fun close() {}
        override fun fullscreen(on: Boolean) {}
        override fun setBrightness(level: Float) {}
        override fun setVolume(level: Float) {}
    }
}
