package dev.nostafobic.qefto

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.cloud.WayBack
import dev.nostafobic.qefto.design.Lang
import dev.nostafobic.qefto.ui.shell.LocalPagePadding
import dev.nostafobic.qefto.design.QeftoLang
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.qeftoBackdrop
import dev.nostafobic.qefto.phonecopy.AnswerCards
import dev.nostafobic.qefto.phonecopy.Check
import dev.nostafobic.qefto.phonecopy.CheckId
import dev.nostafobic.qefto.phonecopy.CheckPage
import dev.nostafobic.qefto.phonecopy.CheckRun
import dev.nostafobic.qefto.phonecopy.CheckSheet
import dev.nostafobic.qefto.phonecopy.CheckBody
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.Fix
import dev.nostafobic.qefto.phonecopy.FolderFact
import dev.nostafobic.qefto.phonecopy.GetBackSheet
import dev.nostafobic.qefto.phonecopy.Holder
import dev.nostafobic.qefto.phonecopy.KindState
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.Locked
import dev.nostafobic.qefto.phonecopy.Looked
import dev.nostafobic.qefto.phonecopy.Mark
import dev.nostafobic.qefto.phonecopy.Next
import dev.nostafobic.qefto.phonecopy.NextPage
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.PieceFacts
import dev.nostafobic.qefto.phonecopy.Proof
import dev.nostafobic.qefto.phonecopy.Reach
import dev.nostafobic.qefto.phonecopy.ReadBack
import dev.nostafobic.qefto.phonecopy.StayingSheet
import dev.nostafobic.qefto.phonecopy.SwitchBook
import dev.nostafobic.qefto.phonecopy.Stand
import dev.nostafobic.qefto.phonecopy.Step
import dev.nostafobic.qefto.phonecopy.SwitchState
import dev.nostafobic.qefto.phonecopy.Told
import dev.nostafobic.qefto.phonecopy.Walk
import dev.nostafobic.qefto.phonecopy.WhatsAppFact
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.QeftoPage
import androidx.compose.ui.semantics.getOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** What the tests of the checkup's pages share: a phone with its apps, made-up facts, and pictures in app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
abstract class CheckPages {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    protected var look by mutableStateOf("jade")
    protected var content by mutableStateOf<Pair<String, @androidx.compose.runtime.Composable () -> Unit>>("" to {})
    protected val now get() = System.currentTimeMillis()
    protected val day = 86_400_000L
    protected val me = Holder("a", "@me", "1f")

    protected fun shoot(name: String) {
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val whole = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle {
            val canvas = android.graphics.Canvas(whole)
            root.draw(canvas)
            val global = Class.forName("android.view.WindowManagerGlobal")
            @Suppress("UNCHECKED_CAST")
            val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(global.getMethod("getInstance").invoke(null)) as List<android.view.View>
            views.filter { it !== root && it.isShown && it.width > 0 }.forEach { it.draw(canvas) }
        }
        val folder = File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Before fun phone() {
        runCatching { androidx.work.WorkManager.initialize(compose.activity, androidx.work.Configuration.Builder().build()) }
        SwitchBook.resetForTest(compose.activity); CheckRun.setForTest(null)
        val pm = shadowOf(compose.activity.packageManager)
        for ((pkg, name) in listOf("com.whatsapp" to "WhatsApp", "org.thoughtcrime.securesms" to "Signal", "com.google.android.apps.authenticator2" to "Authenticator", "a.one" to "Messenger", "a.two" to "Spotify", "a.three" to "Uber", "a.four" to "Duolingo", "a.five" to "Netflix", "a.six" to "Reddit")) {
            val about = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = name; sourceDir = "/data/$pkg.apk" }
            pm.installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = about })
            pm.addActivityIfNotPresent(ComponentName(pkg, "$pkg.Main"))
            pm.addIntentFilterForActivity(ComponentName(pkg, "$pkg.Main"), IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look)) { Box(Modifier.fillMaxSize().qeftoBackdrop()) {
                CompositionLocalProvider(LocalPagePadding provides PaddingValues(16.dp, 40.dp, 16.dp, 40.dp), dev.nostafobic.qefto.design.LocalToast provides dev.nostafobic.qefto.design.ToastState()) { key(content.first) { content.second() } }
            } }
        }
    }
    @After fun end() { QeftoLang.set(compose.activity, Lang.English); SwitchBook.resetForTest(compose.activity); CheckRun.setForTest(null) }

    protected fun show(name: String, c: @androidx.compose.runtime.Composable () -> Unit) = compose.runOnIdle { content = name to c }

    protected fun known(change: (Known) -> Known = { it }) = change(Known(Facts(now, lastRun = now - 1000, pieces = Piece.entries.associateWith { PieceFacts(40, 40, last = now - 1000) } + (Piece.Photos to PieceFacts(8214, 8214, last = now))),
        folders = listOf(FolderFact("/x/Camera", "Camera", 10, 10, true), FolderFact("/x/Documents", "Documents", 5, 5, true)), whatsapp = WhatsAppFact(now - day, on = true, safe = true)))
    protected val told get() = Told(typed = mapOf(me.key to now - day), said = mapOf("codes:com.google.android.apps.authenticator2" to now, "google" to now))
    protected fun book(t: Told = told, out: Set<Piece> = setOf(Piece.Messages, Piece.Apps)) = SwitchState(id = "ab", label = "Galaxy A54", created = 1, on = CopyKind.entries.toSet(), out = out, kinds = CopyKind.entries.associateWith { KindState(now - 1000, 40, "s") }, lastRun = now - 60_000, checked = t)
    protected fun looked(change: (Looked) -> Looked = { it }) = change(Looked(now, listOf(me), listOf(Reach("@me", WayBack(1, true, true, 548))), mapOf(CopyKind.Contacts to ReadBack(318), CopyKind.Calls to ReadBack(452)),
        listOf(Locked("com.google.android.apps.authenticator2", "Authenticator")), whatsapp = true, google = true, proof = Proof(3, 3), photos = 8214))
    protected val someOpen = known { k -> k.copy(facts = k.facts.copy(pieces = k.facts.pieces + (Piece.Photos to PieceFacts(8217, 8002, last = now))), folders = k.folders + FolderFact("/x/Scans", "Scans", 30, 0, false), whatsapp = WhatsAppFact(now - 21 * day, true, true)) }

    protected fun answer(k: Known, b: SwitchState, l: Looked) { org.robolectric.Shadows.shadowOf(compose.activity.application).grantPermissions(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALL_LOG); show("answer$look${k.hashCode()}${b.hashCode()}") { QeftoPage { LargeTitle(dev.nostafobic.qefto.design.tr("Check my phone"), onBack = {}); AnswerCards(k, b, l, {}, {}) } } }
}

/** 3.0.0 (docs/v3/03-checkup.md): the checkup's answer and its pages. Pictures: check-*.png. */
class CheckPagesTest : CheckPages() {
    @Test fun lookAtTheAnswers() {
        answer(someOpen, book(Told(), emptySet()), looked()); shoot("check-answer-open")
        answer(known(), book(), looked()); shoot("check-answer-skipped")
        answer(someOpen, book(), looked()); shoot("check-answer-three")
        QeftoLang.set(compose.activity, Lang.Bangla); answer(someOpen, book(Told()), looked()); shoot("check-answer-bn"); QeftoLang.set(compose.activity, Lang.English)
        for (key in listOf("light", "murano")) { compose.runOnIdle { look = key }; answer(someOpen, book(Told()), looked()); shoot("check-answer-$key") }
    }
    @Config(qualifiers = "w320dp-h1400dp-xhdpi") @Test fun theWholeAnswerOnTheSmallestPhone() { answer(someOpen, book(), looked()); shoot("check-answer-smallest") }
    @Config(qualifiers = "w360dp-h1600dp-xhdpi", fontScale = 1.5f) @Test fun theWholeAnswerWithLargeText() { answer(someOpen, book(), looked()); shoot("check-answer-large"); QeftoLang.set(compose.activity, Lang.Bangla); answer(someOpen, book(), looked()); shoot("check-answer-large-bn") }

    @Test fun lookAtThePopUps() {
        val no = WayBack(0, true, false, 548)
        for ((name, c) in listOf(Check(CheckId.Way, Mark.Not, "Not tested", Fix.Test), Check(CheckId.Telegram, Mark.Not, "Open on no other device", Fix.How), Check(CheckId.WhatsApp, Mark.Not, "Its chat backup is 3 weeks old", Fix.How),
            Check(CheckId.Codes, Mark.Not, "", Fix.How), Check(CheckId.Google, Mark.Not, "", Fix.Look), Check(CheckId.Proof, Mark.Not, "“IMG_1.jpg” didn't come back the same", Fix.Look)).map { it.id.key to it }) {
            show("sheet$name") { CheckSheet(c, book(Told()), looked { it.copy(telegram = listOf(Reach("@me", no)), proof = Proof(3, 2, listOf("IMG_20261224_181500.jpg"))) }) {} }; shoot("check-sheet-$name")
        }
        show("stays") { StayingSheet {} }; shoot("check-sheet-stays")
        show("page") { GetBackSheet(listOf(me), book(), {}, {}) }; shoot("check-sheet-page")
        QeftoLang.set(compose.activity, Lang.Bangla); show("pagebn") { GetBackSheet(listOf(me), book(), {}, {}) }; shoot("check-sheet-page-bn")
    }

    @Test fun theButtonWaitsForEveryBox() {
        CheckRun.setForTest(looked()); shadowOf(compose.activity.application).grantPermissions(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALL_LOG)
        show("reset") { NextPage(Next.Reset, known(), book()) {} }; shoot("check-next-reset")
        compose.onNodeWithText("Open Android's settings").assertIsNotEnabled()
        compose.onNodeWithText("1 more to tick").assertExists()
        show("repair") { NextPage(Next.Repair, known(), book()) {} }; shoot("check-next-repair")
        compose.onNodeWithText("The SIM and the card are out").performClick()
        compose.onNodeWithText("Open Android's settings").assertIsEnabled()
        show("new") { NextPage(Next.New, known(), book()) {} }; shoot("check-next-new")
        show("lost") { NextPage(Next.Lost, known(), book()) {} }; shoot("check-next-lost")
        show("open") { NextPage(Next.Reset, someOpen, book().copy(lastRun = now - day)) {} }; shoot("check-next-open")
        compose.onNodeWithText("3 more to tick").assertExists()
        QeftoLang.set(compose.activity, Lang.Bangla); show("bn") { NextPage(Next.Reset, known(), book()) {} }; shoot("check-next-bn")
    }
}

/** 3.0.0-rc2 (N-457): the walk of light and how it becomes the answer. Pictures: check-walk-*.png. */
class CheckWalkPagesTest : CheckPages() {
    private val went: Map<Step, Stand> = Step.entries.associateWith { s -> when (s) {
        Step.Way -> Stand(mark = Mark.Safe, words = "You can get in without this phone"); Step.Telegram -> Stand(mark = Mark.Not, words = "Open on no other device")
        Step.Calls -> Stand(452, 452, 1f, Mark.Safe); Step.Contacts -> Stand(318, 318, 1f, Mark.Safe); Step.Photos -> Stand(8214, 8214, 0.9f, Mark.Not); Step.Folders -> Stand(9, 9, 1f, Mark.Safe)
        Step.Messages -> Stand(mark = Mark.Not, words = "Android keeps them from Qefto"); Step.Apps -> Stand(67, 67, 0.93f, Mark.Not); Step.Google -> Stand(mark = Mark.Said, words = "It's on")
        Step.Codes -> Stand(mark = Mark.Said, words = "The codes are moved or exported"); Step.WhatsApp -> Stand(mark = Mark.Not, words = "Its chat backup is 3 weeks old"); Step.Proof -> Stand(3, 3, 0f, Mark.Safe) } }

    /** The page with the light at [u], and the answer at [v]. */
    private fun at(u: Float, v: Float = 0f, steps: List<Step> = Step.entries, calm: Boolean = false, k: Known = someOpen, b: SwitchState = book(Told(), emptySet())) {
        compose.mainClock.autoAdvance = false
        val walk = Walk(steps, went, calm = calm).apply { setForTest(u, v) }
        show("walk$u$v$look$calm${steps.size}${QeftoLang.current}") { QeftoPage { LargeTitle(dev.nostafobic.qefto.design.tr("Check my phone"), onBack = {}); CheckBody(walk, k, b, looked().takeIf { v > 0f }, CheckRun.Going(steps, went), {}, {}) } }
        compose.waitForIdle(); compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
    }

    @Test fun lookWhileItChecks() {
        for ((i, u) in listOf(0.02f, 0.3f, 0.5f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f, 3.5f, 4.5f, 5.5f, 6.5f, 7.5f, 8.5f, 9.4f, 10.4f, 11.3f, 11.5f, 11.8f).withIndex()) { at(u); shoot("check-walk-${"%02d".format(i)}") }
        for ((i, v) in listOf(0.15f, 0.3f, 0.45f, 0.6f, 0.8f, 1f).withIndex()) { at(12f, v); shoot("check-walk-a$i") }
        at(4.5f, steps = Step.entries - setOf(Step.Google, Step.Codes, Step.WhatsApp)); shoot("check-walk-few")
        at(4.5f, calm = true); shoot("check-walk-calm")
        for (key in listOf("light", "murano", "dark", "linen")) { compose.runOnIdle { look = key }; at(9.5f); shoot("check-walk-$key") }
        QeftoLang.set(compose.activity, Lang.Bangla); compose.runOnIdle { look = "jade" }; at(4.5f); shoot("check-walk-bn")
    }
    @Config(qualifiers = "w320dp-h568dp-xhdpi") @Test fun theWalkOnTheSmallestPhone() { at(4.5f); shoot("check-walk-smallest"); at(11.5f); shoot("check-walk-smallest-proof"); at(12f, 1f); shoot("check-walk-smallest-answer") }
    @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1.5f) @Test fun theWalkWithLargeText() { at(4.5f); shoot("check-walk-large"); QeftoLang.set(compose.activity, Lang.Bangla); at(1.5f); shoot("check-walk-large-bn") }

    /** Nothing open: the phone stays in the middle, and its line stays closed. */
    @Test fun lookWhenEverythingIsSafe() {
        org.robolectric.Shadows.shadowOf(compose.activity.application).grantPermissions(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALL_LOG)
        for ((i, v) in listOf(0.3f, 0.6f, 1f).withIndex()) { at(12f, v, k = known(), b = book()); shoot("check-walk-good$i") }
    }

    /** The card has its height from the first picture on, before it's known which checks this phone has. */
    @Test fun theCardDoesntGrowAsItBegins() {
        compose.mainClock.autoAdvance = false
        val walk = Walk()
        var going by mutableStateOf(CheckRun.Going(emptyList()))
        show("begins") { QeftoPage { CheckBody(walk, null, book(), null, going, {}, {}) } }
        compose.waitForIdle(); repeat(3) { compose.mainClock.advanceTimeByFrame() }
        fun tall() = compose.onNode(androidx.compose.ui.test.hasClickAction()).fetchSemanticsNode().size.height
        val before = tall()
        compose.runOnIdle { going = CheckRun.Going(Step.entries, went) }; compose.waitForIdle(); repeat(5) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(12, walk.n); assertEquals(before, tall())
    }

    /** A tap makes it a little faster; it never skips to the answer. */
    @Test fun aTapOnlyHurriesIt() {
        compose.mainClock.autoAdvance = false
        val walk = Walk(Step.entries, went)
        show("tap") { QeftoPage { CheckBody(walk, someOpen, book(), looked(), CheckRun.Going(Step.entries, went), {}, {}) } }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(2_000)
        val before = walk.u
        assertTrue("it has begun: $before", before in 1f..4f)
        compose.onNodeWithText("It only looks, and changes nothing. Tap to go a little faster.").assertExists()
        compose.onNode(androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.SemanticsMatcher("faster") { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == "Go a little faster" }).performClick()
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        assertTrue("nothing is skipped: ${walk.u}", walk.u - before < 0.2f); assertFalse(walk.answering)
        compose.onNodeWithText("It only looks, and changes nothing. Going a little faster.").assertExists()
        compose.mainClock.advanceTimeBy(8_500)
        assertTrue("and it comes to its end", walk.answering)
        compose.mainClock.autoAdvance = true; compose.waitForIdle()
        assertEquals(1f, walk.v, 0f); compose.onNodeWithText("Worst first. Tap one to see more.").assertExists()
    }
}
