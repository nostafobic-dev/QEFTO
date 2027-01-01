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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.cloud.CloudNode
import dev.nostafobic.qefto.design.Lang
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.QeftoLang
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.ToastState
import dev.nostafobic.qefto.design.qeftoBackdrop
import dev.nostafobic.qefto.files.InstalledApp
import dev.nostafobic.qefto.phonecopy.AppEntry
import dev.nostafobic.qefto.phonecopy.AppFile
import dev.nostafobic.qefto.phonecopy.AppSheet
import dev.nostafobic.qefto.phonecopy.AppState
import dev.nostafobic.qefto.phonecopy.AppsBack
import dev.nostafobic.qefto.phonecopy.AppsPage
import dev.nostafobic.qefto.phonecopy.AppsShown
import dev.nostafobic.qefto.phonecopy.BackSheet
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.KindState
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.LevelsSheet
import dev.nostafobic.qefto.phonecopy.PhoneFacts
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.PieceSheet
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.SwitchState
import dev.nostafobic.qefto.ui.shell.LocalPagePadding
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** 3.0.0 (docs/v3/05-apps.md): Switch's Apps tab and its pop-ups. Pictures: app/build/screenshots/apps-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class AppsPagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var look by mutableStateOf("jade")
    private var name by mutableStateOf("")
    private var content by mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})
    private val now = System.currentTimeMillis()
    private val day = 86_400_000L

    @After fun end() { AppsBack.setForTest(null); QeftoLang.set(compose.activity, Lang.English) }

    private fun shoot(name: String) {
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val whole = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle {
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
        if (!first) { compose.runOnIdle { content = c; name = key }; return }
        content = c; name = key
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look)) { Box(Modifier.fillMaxSize().qeftoBackdrop()) {
                CompositionLocalProvider(LocalPagePadding provides PaddingValues(16.dp, 40.dp, 16.dp, 90.dp), LocalToast provides ToastState()) { key(name) { content() } }
            } }
        }
    }

    /** A made-up icon: a letter on a colour. */
    private fun icon(letter: String, colour: Int): ByteArray = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { b -> Canvas(b).apply {
            drawRoundRect(0f, 0f, 96f, 96f, 24f, 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour })
            drawText(letter, 48f, 66f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = 52f; textAlign = Paint.Align.CENTER; isFakeBoldText = true })
        } }.compress(Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()

    private fun entry(label: String, colour: Int, from: String = "com.android.vending", own: Boolean = false, version: String = "7.12.1", size: Long = 84_000_000) = AppEntry("org.made." + label.lowercase().replace(' ', '.'), label, version, 712, from, own, size, icon = icon(label.take(1), colour))
    private fun file(e: AppEntry, ago: Long, version: String = e.version, code: Long = e.code, kept: Boolean = false) = AppFile(CloudNode(e.pkg + code, "f", "${e.label.replace(' ', '_')}-$version${if (kept) " · kept" else ""}.apks", false, true, size = e.size), "a1b2", e.pkg, code, "", now - ago)
    private fun here(e: AppEntry, files: List<AppFile> = emptyList(), listed: Boolean = true, out: Boolean = false) = AppState(e, InstalledApp(e.pkg, e.label, e.version, e.size, false, true, now - 90 * day,
        android.content.pm.ApplicationInfo().apply { packageName = e.pkg; flags = 0 }), files, listed, out)

    private val signal = entry("Signal", 0xFF3B45FD.toInt()); private val chess = entry("Chess by a friend", 0xFF6B4A2F.toInt(), from = "", version = "1.4", size = 6_200_000)
    private val apps = listOf(here(chess), here(signal, listOf(file(signal, 20 * day), file(signal, 52 * day, "7.9.0", 709, kept = true))), here(entry("Camera", 0xFF4A5560.toInt(), from = "", own = true)),
        here(entry("F-Droid", 0xFF1560A8.toInt(), from = "", version = "1.23.1", size = 12_000_000)), here(entry("NewPipe", 0xFFCD201F.toInt(), from = "org.fdroid.fdroid").let { it }, listOf(file(entry("NewPipe", 0), 3 * day))),
        here(entry("Maps", 0xFF1A8A45.toInt())), here(entry("Old scanner", 0xFF4A5560.toInt(), from = ""), out = true), here(entry("Spotify", 0xFF12833C.toInt()), listed = false),
        AppState(entry("Duolingo", 0xFF3F8F01.toInt()), null, listOf(file(entry("Duolingo", 0), 40 * day))), AppState(entry("Tiny player", 0xFF7A5C00.toInt(), from = ""), null, listOf(file(entry("Tiny player", 0), 200 * day))))
    private val book = SwitchState("a1b2c3d4", "Galaxy A54", now - 60 * day, kinds = mapOf(CopyKind.Apps to KindState(now - 2 * 3_600_000L, 8, "x")), lastRun = now - 3_600_000L, appsOut = setOf("org.made.old.scanner"))
    private val known get() = Known(Facts(now, pieces = mapOf(Piece.Apps to PhoneFacts.appFacts(apps, book)), lastRun = now - 3_600_000L, apart = 1), apps = apps)
    private val saved = apps.map { if (it.missing) it.copy(files = listOf(file(it.entry, day))) else it.copy(listed = true) }.filter { it.app != null }

    @Test fun theTab() {
        page("all") { AppsPage(known, book, {}) }; shoot("apps-all")
        page("open") { AppsPage(known, book, {}, AppsShown.Open) }; shoot("apps-open")
        page("alone") { AppsPage(known, book, {}, AppsShown.Alone) }; shoot("apps-alone")
        page("none") { AppsPage(known.copy(apps = saved), book, {}, AppsShown.Open) }; shoot("apps-none-open")
        page("off") { AppsPage(null, SwitchState(), {}) }; shoot("apps-off")
        page("all2") { AppsPage(known, book, {}) }
        for (key in listOf("light", "murano", "cobalt")) { compose.runOnIdle { look = key }; shoot("apps-all-$key") }
        compose.runOnIdle { look = "jade" }; QeftoLang.set(compose.activity, Lang.Bangla); shoot("apps-all-bn")
    }

    @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.5f) @Test fun largeTextOnASmallPhone() { page("all") { AppsPage(known, book, {}) }; shoot("apps-large") }
    @Config(qualifiers = "w320dp-h568dp-xhdpi") @Test fun theSmallestPhone() { page("all") { AppsPage(known, book, {}) }; shoot("apps-smallest"); QeftoLang.set(compose.activity, Lang.Bangla); shoot("apps-smallest-bn") }

    @Test fun thePopUps() {
        page("saved") { AppSheet(apps[1], book) {} }; shoot("apps-sheet-saved")
        page("missing") { AppSheet(apps[0], book) {} }; shoot("apps-sheet-missing")
        page("gone") { AppSheet(apps[9], book) {} }; shoot("apps-sheet-gone")
        page("levels") { LevelsSheet {} }; shoot("apps-levels")
        page("home") { PieceSheet(Piece.Apps, known, book, {}, {}) {} }; shoot("apps-home-sheet")
        QeftoLang.set(compose.activity, Lang.Bangla)
        page("savedbn") { AppSheet(apps[1], book) {} }; shoot("apps-sheet-saved-bn")
        page("homebn") { PieceSheet(Piece.Apps, known, book, {}, {}) {} }; shoot("apps-home-sheet-bn")
    }

    @Test fun installingAgain() {
        fun one(a: AppState, at: AppsBack.At, why: String = "", part: Float = 0f) = AppsBack.One(a.entry, if (a.entry.from.isEmpty()) AppsBack.Way.File(file(a.entry, day)) else AppsBack.Way.Store(a.entry.from), at, why, part)
        val list = listOf(one(apps[0], AppsBack.At.Here), one(apps[9], AppsBack.At.Failed, AppsBack.DAMAGED), one(apps[3], AppsBack.At.Asking), one(apps[1], AppsBack.At.Fetching, part = 0.4f), one(apps[8], AppsBack.At.Waiting))
        AppsBack.setForTest(AppsBack.Going(list, 2))
        page("going") { BackSheet {} }; shoot("apps-back")
        compose.onNodeWithText("Skip this one").assertExists()
        compose.onNodeWithText("Pause").performClick(); compose.onNodeWithText("Go on").assertExists()
        compose.runOnIdle { AppsBack.setForTest(AppsBack.Going(list.map { if (it.over) it else it.copy(at = AppsBack.At.Here) }, 4)) }; shoot("apps-back-end")
        compose.runOnIdle { AppsBack.setForTest(AppsBack.Going(list, 2, paused = true, permission = true)) }; shoot("apps-back-allow")
    }

    @Test fun holdingOneChoosesSeveral() {
        SwitchBook.resetForTest(compose.activity)
        page("all") { AppsPage(known, book, {}) }
        compose.onNodeWithContentDescription("Save Chess by a friend").assertExists()
        compose.onNodeWithText("Signal").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        compose.waitForIdle(); compose.onNodeWithText("Chess by a friend").performClick()
        shoot("apps-choosing")
        compose.onNodeWithContentDescription("Save Chess by a friend").assertDoesNotExist()
    }
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performSemanticsAction(key: androidx.compose.ui.semantics.SemanticsPropertyKey<androidx.compose.ui.semantics.AccessibilityAction<() -> Boolean>>) = fetchSemanticsNode().let { n -> compose.runOnUiThread { n.config[key].action!!.invoke() } }
}
