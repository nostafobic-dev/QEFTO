package dev.nostafobic.qefto

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.qeftoBackdrop
import dev.nostafobic.qefto.phonecopy.AccountPage
import dev.nostafobic.qefto.phonecopy.ContactRow
import dev.nostafobic.qefto.phonecopy.Copying
import dev.nostafobic.qefto.phonecopy.Kept
import dev.nostafobic.qefto.phonecopy.NextCopy
import dev.nostafobic.qefto.phonecopy.NowCard
import dev.nostafobic.qefto.phonecopy.PhoneFacts
import dev.nostafobic.qefto.phonecopy.CopiesPage
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.DataPage
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.FolderFact
import dev.nostafobic.qefto.phonecopy.Hold
import dev.nostafobic.qefto.phonecopy.HomeAct
import dev.nostafobic.qefto.phonecopy.HomePage
import dev.nostafobic.qefto.phonecopy.KindState
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.Mark
import dev.nostafobic.qefto.phonecopy.Night
import dev.nostafobic.qefto.phonecopy.Opened
import dev.nostafobic.qefto.phonecopy.OpenedCopy
import dev.nostafobic.qefto.phonecopy.Person
import dev.nostafobic.qefto.phonecopy.PieceFacts
import dev.nostafobic.qefto.phonecopy.PieceSheet
import dev.nostafobic.qefto.phonecopy.SetupPage
import dev.nostafobic.qefto.phonecopy.Standing
import dev.nostafobic.qefto.phonecopy.SwitchSettingsPage
import dev.nostafobic.qefto.phonecopy.SwitchState
import dev.nostafobic.qefto.design.Lang
import dev.nostafobic.qefto.design.QeftoLang
import dev.nostafobic.qefto.ui.shell.LocalPagePadding
import dev.nostafobic.qefto.phonecopy.PhoneAround
import dev.nostafobic.qefto.phonecopy.PhoneFigure
import dev.nostafobic.qefto.phonecopy.PhonePose
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.PieceSays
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

/** 3.0.0 (docs/v3/02-switch-home.md): the phone in Switch and its Home. Pictures: app/build/screenshots/switch-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class SwitchHomeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var look by mutableStateOf("jade")

    private fun shoot(name: String) {
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val whole = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle {
            val canvas = android.graphics.Canvas(whole)
            root.draw(canvas)
            // A pop-up is a window of its own, drawn over the page.
            val global = Class.forName("android.view.WindowManagerGlobal")
            @Suppress("UNCHECKED_CAST")
            val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(global.getMethod("getInstance").invoke(null)) as List<android.view.View>
            views.filter { it !== root && it.isShown && it.width > 0 }.forEach { it.draw(canvas) }
        }
        val folder = File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val three = mapOf(Piece.Photos to PieceSays(1f, Mark.Safe, "8,214"), Piece.Contacts to PieceSays(1f, Mark.Safe, "318"), Piece.Calls to PieceSays(1f, Mark.Safe, "452"),
        Piece.Folders to PieceSays(0.8f, Mark.Not, "4 of 5"), Piece.Messages to PieceSays(0f, Mark.Blind, "Not possible yet"), Piece.Apps to PieceSays(0.95f, Mark.Not, "40 of 42"))

    private val now = 1_798_826_000_000L
    private val day = 86_400_000L
    private val hour = 3_600_000L

    /** The demo's phone: a folder, some calls and two apps aren't safe; messages can't be copied yet, as on every phone now. */
    private fun facts(change: (Facts) -> Facts = { it }) = change(Facts(now, pieces = mapOf(
        Piece.Photos to PieceFacts(8214, 8214, last = now), Piece.Folders to PieceFacts(5, 4, last = now), Piece.Contacts to PieceFacts(318, 318, last = now - 20 * hour),
        Piece.Calls to PieceFacts(452, 440, last = now - 2 * hour), Piece.Messages to PieceFacts(on = false), Piece.Apps to PieceFacts(42, 40, last = now - 2 * hour)),
        lastRun = now - 2 * hour, bytes = 23_400_000_000L, cannot = setOf(Piece.Messages)))

    private fun Facts.with(piece: Piece, p: PieceFacts) = copy(pieces = pieces + (piece to p))
    private val allSafe = facts { it.with(Piece.Folders, PieceFacts(5, 5, last = now)).with(Piece.Calls, PieceFacts(452, 452, last = now - hour)).with(Piece.Apps, PieceFacts(42, 42, last = now - hour)) }

    /** Every state of docs/v3/02-switch-home.md, by its name. */
    private val states: Map<String, Facts> = linkedMapOf(
        "three" to facts(), "safe" to allSafe, "out" to allSafe.with(Piece.Calls, PieceFacts(on = false)).copy(out = setOf(Piece.Calls, Piece.Messages)),
        "none" to facts { it.copy(setUp = false, lastRun = 0) }, "telegram" to facts { it.copy(telegram = false, setUp = false, lastRun = 0) }, "first" to facts { it.copy(lastRun = 0) },
        "wifi" to allSafe.with(Piece.Photos, PieceFacts(8214, 8002, last = now)).copy(hold = Hold.Wifi, waiting = 212), "missed" to facts { it.copy(missed = "no Wi-Fi", lastRun = now - 30 * hour) },
        "old" to allSafe.copy(lastRun = now - 22 * day), "stuck" to allSafe.copy(lastRun = now - 9 * day, hold = Hold.Stopped),
        "slow" to allSafe.with(Piece.Photos, PieceFacts(8214, 8002, last = now)).copy(hold = Hold.Slow, hours = 6), "redo" to allSafe.with(Piece.Apps, PieceFacts(0, 0)).copy(redo = 0.5f),
        "beyond" to facts { it.copy(beyond = listOf(dev.nostafobic.qefto.phonecopy.CheckId.Way, dev.nostafobic.qefto.phonecopy.CheckId.WhatsApp)) })

    private fun say(name: String) = Standing.say(states.getValue(name), "today, 03:12", "23 GB")

    @Test fun whatHomeSaysInEveryState() {
        assertEquals("3 things aren't safe yet" to "Last copy today, 03:12 · 23 GB", say("three").let { it.big to it.small })
        assertEquals(setOf(Piece.Folders, Piece.Calls, Piece.Apps), say("three").open.toSet())
        assertEquals("4 of 5", say("three").pieces.getValue(Piece.Folders).words); assertEquals("named, and not counted (N-455)", PieceSays(0f, Mark.Blind, "Not possible yet"), say("three").pieces.getValue(Piece.Messages))
        assertEquals("once Qefto can copy them they count", 4, Standing.open(states.getValue("three").copy(cannot = emptySet())).size)
        assertEquals("Everything Qefto can check is safe", say("safe").big); assertTrue("only then the case closes", say("safe").closed)
        assertEquals("Everything you chose is safe" to "Left out: Calls", say("out").let { it.big to it.small }); assertFalse("never with something left out", say("out").closed)
        assertEquals(Mark.Out, say("out").pieces.getValue(Piece.Calls).mark); assertEquals(Mark.Blind, say("out").pieces.getValue(Piece.Messages).mark)
        assertEquals("Nothing is backed up yet" to listOf(HomeAct.SetUp), say("none").let { it.big to it.acts })
        assertEquals("Connect Telegram to keep your copies there" to listOf(HomeAct.Connect, HomeAct.Emergency), say("telegram").let { it.big to it.acts })
        assertEquals("The first copy hasn't run yet", say("first").big)
        assertEquals("Waiting for Wi-Fi" to "212 photos go up as soon as it's there.", say("wifi").let { it.big to it.small }); assertEquals("212 left", say("wifi").pieces.getValue(Piece.Photos).words)
        assertEquals("Not last night: no Wi-Fi", say("missed").small)
        assertEquals("Your copy is 3 weeks old" to "3 weeks old", say("old").let { it.big to it.pieces.getValue(Piece.Photos).words })
        assertEquals("No copy for 9 days" to listOf(HomeAct.Fix, HomeAct.Check), say("stuck").let { it.big to it.acts })
        assertEquals("About 6 hours left. It goes on by itself.", say("slow").small)
        // N-456: what the checkup found besides the pieces is counted too, and named.
        assertEquals("5 things aren't safe yet" to "Also: Your passphrase, WhatsApp", say("beyond").let { it.big to it.also })
        assertEquals(listOf(HomeAct.Check, HomeAct.Emergency), say("slow").acts)
        fun offline(name: String) = Standing.say(states.getValue(name).copy(offline = true), "today, 03:12", "23 GB")
        assertEquals("No internet now. It goes on by itself." to listOf(HomeAct.Check, HomeAct.Emergency), offline("three").let { it.small to it.acts })
        assertEquals("nothing waits, so nothing is urgent", say("safe"), offline("safe"))
        assertEquals("Making a new copy" to "Not yet", say("redo").let { it.big to it.pieces.getValue(Piece.Apps).words }); assertFalse(say("redo").closed)
        assertEquals("what Cloud keeps has its number before the first copy", "4 of 5", say("first").pieces.getValue(Piece.Folders).words)
    }

    /** The rules that must never break, whatever the numbers: nothing is called safe that isn't. */
    @Test fun nothingIsEverCalledSafeThatIsnt() {
        val dice = kotlin.random.Random(3)
        repeat(4_000) {
            val f = Facts(now, setUp = dice.nextInt(8) > 0, telegram = dice.nextInt(8) > 0, pieces = Piece.entries.filter { dice.nextInt(9) > 0 }.associateWith { val n = dice.nextInt(0, 400); PieceFacts(n, dice.nextInt(0, n + 1).let { s -> if (dice.nextBoolean()) n else s }, dice.nextInt(6) > 0, if (dice.nextInt(7) == 0) 0 else now - dice.nextLong(0, 14 * day)) },
                out = Piece.entries.filterTo(HashSet()) { dice.nextInt(6) == 0 }, lastRun = if (dice.nextInt(9) == 0) 0 else now - dice.nextLong(0, 14 * day), missed = "no Wi-Fi".takeIf { dice.nextInt(5) == 0 }, hold = Hold.entries[dice.nextInt(4)], redo = if (dice.nextInt(9) == 0) dice.nextFloat() else null)
            val says = Standing.say(f, "x")
            val missing = Piece.entries.filter { p -> f.pieces[p].let { it == null || !it.on || it.safe < it.total || it.last <= 0 && it.total == 0 || it.last in 1 until now - 7 * day } }
            val dead = !f.setUp || !f.telegram || f.lastRun > 0 && now - f.lastRun > 7 * day
            for (p in Piece.entries) { val one = says.pieces.getValue(p); if (p in missing || dead) assertTrue("$p in $f", one.mark != Mark.Safe && one.full < 1f) }
            if (says.closed) assertTrue("$f", missing.isEmpty() && !dead && f.out.none { it in missing } && f.lastRun > 0 && f.redo == null)
            if (says.big.startsWith("Everything Qefto")) assertTrue("$f", missing.isEmpty() && !dead)
            // Messages can't be copied yet: they don't count, and are never called safe either.
            val yet = Standing.say(f.copy(cannot = setOf(Piece.Messages)), "x")
            if (yet.closed) assertTrue("$f", (missing - Piece.Messages).isEmpty() && !dead)
            if (Piece.Messages in missing) assertEquals(Mark.Blind, yet.pieces.getValue(Piece.Messages).mark)
        }
        assertEquals("one of ten thousand missing isn't full", 0.97f, Standing.part(facts().with(Piece.Photos, PieceFacts(10_000, 9_999, last = now)), Piece.Photos), 0f)
        assertEquals("nothing to lose is safe, once it was looked at", 1f, Standing.part(facts().with(Piece.Calls, PieceFacts(0, 0, last = now)), Piece.Calls), 0f)
    }

    // ---- Pictures ------------------------------------------------------------------------------------------------------------

    private val book = SwitchState("a1b2c3d4", "Galaxy A54", now - 60 * day, setOf(CopyKind.Contacts, CopyKind.Calls), kinds = mapOf(CopyKind.Contacts to KindState(now - 20 * hour, 318, "x"), CopyKind.Calls to KindState(now - 2 * hour, 452, "y")), lastRun = now - 2 * hour,
        nights = (0..6).map { back -> Night(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(System.currentTimeMillis() - back * day)), photos = 41 - back * 5, calls = 6, ran = back != 3, why = if (back == 3) "no Wi-Fi" else "") }.reversed())
    private val folders = listOf(FolderFact("/a/WhatsApp", "WhatsApp", 2840, 0, false), FolderFact("/a/Camera", "Camera", 7260, 7260, true), FolderFact("/a/Documents", "Documents", 97, 97, true), FolderFact("/a/Download", "Download", 312, 312, true), FolderFact("/a/Screenshots", "Screenshots", 642, 642, true))
    private val photos = listOf("Camera" to 7260, "Screenshots" to 642, "Downloads folder" to 312)

    private var name by mutableStateOf("three")
    private var content by mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})

    private fun page(c: @androidx.compose.runtime.Composable () -> Unit) {
        content = c
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look)) {
                Box(Modifier.fillMaxSize().qeftoBackdrop()) {
                    CompositionLocalProvider(LocalPagePadding provides PaddingValues(16.dp, 40.dp, 16.dp, 90.dp), dev.nostafobic.qefto.design.LocalToast provides dev.nostafobic.qefto.design.ToastState()) { content() }
                }
            }
        }
    }
    private val gb = 1_000_000_000L
    private fun known(state: String) = Known(states.getValue(state), folders, photos = photos, kept = mapOf(Kept.Photos to 11 * gb, Kept.Videos to 34 * gb, Kept.Others to 46 * gb / 10, Kept.Apps to 14 * gb / 10))
    /** The phone's clock is the test's own, so the week ends on its last night. */
    private fun home() = page { androidx.compose.runtime.key(name) { HomePage(known(name).let { it.copy(facts = it.facts) }, if (name == "none" || name == "telegram") SwitchState() else book.copy(created = System.currentTimeMillis() - 60 * day,
        checked = if (name == "beyond") dev.nostafobic.qefto.phonecopy.Told(at = System.currentTimeMillis(), open = setOf("way", "codes")) else book.checked), {}, {}) } }

    @After fun english() { QeftoLang.set(compose.activity, Lang.English) }

    @Test fun lookAtHomeInEveryState() {
        home()
        for (state in states.keys) { compose.runOnIdle { name = state }; shoot("switch-home-$state") }
        QeftoLang.set(compose.activity, Lang.Bangla)
        for (state in listOf("three", "old", "none", "safe", "beyond")) { compose.runOnIdle { name = state }; shoot("switch-home-bn-$state") }
        QeftoLang.set(compose.activity, Lang.English); compose.runOnIdle { name = "three" }
        for (key in listOf("light", "murano", "radar")) { compose.runOnIdle { look = key }; shoot("switch-home-$key") }
    }

    @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.5f) @Test fun homeWithLargeTextOnASmallPhone() { home(); shoot("switch-home-large"); compose.onNodeWithContentDescription("Messages: Qefto can't see this. Not possible yet").assertExists() }
    @Config(qualifiers = "w320dp-h568dp-xhdpi") @Test fun homeOnTheSmallestPhone() { home(); shoot("switch-home-smallest"); QeftoLang.set(compose.activity, Lang.Bangla); compose.runOnIdle { name = "old" }; shoot("switch-home-smallest-bn") }

    /** N-457: all of Home, longer than a screen. */
    @Config(qualifiers = "w411dp-h1500dp-xhdpi") @Test fun theWholeOfHome() {
        home(); shoot("switch-home-whole")
        QeftoLang.set(compose.activity, Lang.Bangla); compose.runOnIdle { name = "safe" }; shoot("switch-home-whole-bn"); QeftoLang.set(compose.activity, Lang.English); compose.runOnIdle { name = "three" }
        for (key in listOf("light", "dark", "murano", "linen")) { compose.runOnIdle { look = key }; shoot("switch-home-whole-$key") }
        compose.onNodeWithContentDescription("51 GB kept in your Telegram. Videos 34 GB, Photos 11 GB, Other files 4.6 GB, Apps 1.4 GB").assertExists()
    }
    @Config(qualifiers = "w320dp-h1900dp-xhdpi") @Test fun theWholeOfHomeOnANarrowPhone() { home(); shoot("switch-home-whole-narrow"); QeftoLang.set(compose.activity, Lang.Bangla); compose.runOnIdle { name = "old" }; shoot("switch-home-whole-narrow-bn") }
    @Config(qualifiers = "w360dp-h2200dp-xhdpi", fontScale = 1.5f) @Test fun theWholeOfHomeWithLargeText() { home(); shoot("switch-home-whole-large") }

    /** Before the first night has come, no day is called one on which nothing ran. */
    @Config(qualifiers = "w411dp-h1500dp-xhdpi") @Test fun theFirstDay() {
        val first = book.copy(created = System.currentTimeMillis(), nights = emptyList(), lastRun = 0L)
        // The week goes by the clock here, not by the facts' own.
        fun today(state: String) = known(state).let { it.copy(facts = it.facts.copy(now = System.currentTimeMillis())) }
        page { HomePage(today("first"), first, {}, {}) }; shoot("switch-home-first-day")
        compose.onNodeWithText("Tonight is the first night").assertExists(); compose.onNodeWithText("Didn't run").assertDoesNotExist()
        compose.runOnIdle { content = { androidx.compose.runtime.key("third") { HomePage(today("three"), first.copy(created = System.currentTimeMillis() - 2 * day, nights = listOf(-2L, -1L).map { Night(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(System.currentTimeMillis() + it * day)), photos = 4, ran = it == -2L, why = if (it == -1L) "no Wi-Fi" else "") }), {}, {}) } } }
        shoot("switch-home-third-day")
        compose.onNodeWithText("1 of 2 days").assertExists(); compose.onNodeWithText("Nothing yet today").assertExists()
    }

    /** What's being copied, and that the card says the truth about a slow line. */
    @Test fun lookAtWhatItsDoing() {
        val (b, k) = book to known("three")
        fun now(name: String, going: Copying?) { compose.runOnIdle { content = { androidx.compose.runtime.key(name) { Column(Modifier.padding(16.dp)) { NowCard(k, b, going) {} } } } }; shoot("switch-now-$name") }
        page {}
        now("apps", Copying(R.drawable.ic_apps, "Apps", 12, 67, 612_000_000, 3_400_000_000)); compose.onNodeWithText("Copying now: Apps").assertExists(); compose.onNodeWithText("18%").assertExists()
        now("contacts", Copying(R.drawable.ic_people, "Contacts", 2, 3)); 
        dev.nostafobic.qefto.cloud.TelegramLimits.slowed.value = System.currentTimeMillis()
        now("slow", Copying(R.drawable.ic_apps, "Apps", 12, 67, 612_000_000, 3_400_000_000)); compose.onNodeWithText("Telegram is limiting the speed. It goes on by itself.").assertExists()
        dev.nostafobic.qefto.cloud.TelegramLimits.slowed.value = 0L
        now("next", null)
        // Its bar goes on for as long as it looks, so the clock stands still for this one.
        compose.mainClock.autoAdvance = false; now("looking", Copying(R.drawable.ic_backup, "")); repeat(20) { compose.mainClock.advanceTimeByFrame() }; shoot("switch-now-looking"); compose.onNodeWithText("Looking for new files").assertExists()
    }

    /** When the next copy comes, in every case. */
    @Test fun whenTheNextCopyComes() {
        val can = setOf(CopyKind.Contacts, CopyKind.Calls)
        val noon = java.util.Calendar.getInstance().apply { set(2027, 0, 2, 12, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
        fun b(contacts: Long, calls: Long) = book.copy(kinds = mapOf(CopyKind.Contacts to KindState(contacts, 1), CopyKind.Calls to KindState(calls, 1)))
        val calm = Known(Facts(noon))
        assertEquals("calls are due three hours after the last, a quarter of an hour early", noon - hour + 165 * 60_000, NextCopy.from(b(noon, noon - hour), calm, can, noon))
        assertEquals("overdue is now", noon, NextCopy.from(b(noon, noon - 5 * hour), calm, can, noon)); assertEquals("never copied is now", noon, NextCopy.from(book.copy(kinds = emptyMap()), calm, can, noon))
        assertEquals("a photo waits", noon, NextCopy.from(b(noon, noon), calm.copy(facts = Facts(noon, waiting = 3)), can, noon)); assertTrue("but not one in no backed-up folder", NextCopy.from(b(noon, noon), calm.copy(facts = Facts(noon, waiting = 3), outside = 3), can, noon) > noon)
        assertEquals("nothing is turned on", 0L, NextCopy.from(book.copy(on = emptySet()), calm, can, noon))
        fun say(from: Long, needs: NextCopy.Needs? = null, wifi: Boolean = true, charging: Boolean = false) = NextCopy.say(from, needs, wifi, charging, noon)
        assertEquals("Next copy within the hour" to "Only on Wi-Fi", say(noon)); assertEquals("Waiting for the charger" to "The next copy starts by itself then.", say(noon, NextCopy.Needs.Charger))
        assertEquals("what's missing now says nothing about a copy that's hours away", "Next copy around ${dev.nostafobic.qefto.design.timeText(noon + 2 * hour)}" to "On Wi-Fi, while it's charging", say(noon + 2 * hour, NextCopy.Needs.Charger, charging = true))
        assertEquals("Next copy tomorrow, around ${dev.nostafobic.qefto.design.timeText(noon + 20 * hour)}" to "Also on mobile data", say(noon + 20 * hour, wifi = false))
    }

    /** What the copies in the cloud are, for the card that says how much room they take. */
    @Test fun whatTakesTheRoom() {
        fun node(source: String?, name: String = "x.bin", mime: String = "", folder: Boolean = false) = dev.nostafobic.qefto.cloud.CloudNode("1", "", name, folder, true, 5, mime, source = source)
        fun of(source: String?, name: String = "x.bin", mime: String = "") = PhoneFacts.kindOf(node(source, name, mime), "ab")
        assertEquals(listOf(Kept.Videos, Kept.Photos, Kept.Others, Kept.Apps, Kept.Others), listOf(of("dir:Camera/a.mp4:1:2", "a.mp4", "video/mp4"), of("cam:a.jpg:1:2", "a.jpg"), of("dir:Documents/a.pdf:1:2", "a.pdf"), of("phone:ab:app/x/1/s:1:2"), of("phone:ab:contacts:1:2")))
        assertEquals("another phone's copies, and files nobody backed up", listOf(null, null), listOf(of("phone:cd:app/x/1/s:1:2"), of(null)))
    }

    /** N-457: the marker rises behind a held word, covers it, and goes again; the tap still opens what's behind it. */
    @Test fun theMarkerRises() {
        home(); compose.waitForIdle(); compose.mainClock.autoAdvance = false
        val word = compose.onNodeWithContentDescription("Folders: Not safe yet. 4 of 5")
        word.performTouchInput { down(center) }
        for ((i, ms) in listOf(32L, 64L, 240L).withIndex()) { compose.mainClock.advanceTimeBy(ms); shoot("switch-marker-$i") }
        word.performTouchInput { up() }
        compose.mainClock.autoAdvance = true; compose.waitForIdle(); shoot("switch-marker-open")
        compose.onNodeWithText("Leave out").assertExists()
    }

    @Test fun whatsBehindEachThing() {
        home()
        for (p in listOf(Piece.Folders, Piece.Photos, Piece.Messages, Piece.Contacts)) {
            page0(p); shoot("switch-sheet-${p.key}")
        }
    }
    private fun page0(p: Piece) = compose.runOnIdle { content = { androidx.compose.runtime.key(p) { PieceSheet(p, known("three"), book, {}, {}) {} } } }

    @Test fun lookAtTheOtherPages() {
        page { DataPage(known("three"), book, {}, {}) }; shoot("switch-data")
        for ((key, c) in linkedMapOf<String, @androidx.compose.runtime.Composable () -> Unit>("setup" to { SetupPage(known("three"), SwitchState(), {}, {}) }, "settings" to { SwitchSettingsPage(book, {}, {}) }, "account" to { AccountPage(book, {}, {}) },
            "copies" to { CopiesPage(CopyKind.Contacts, null) {} },
            "opened" to { OpenedCopy(Opened.People(now - 9 * day, people, people.take(3), people.takeLast(4))) {} })) { compose.runOnIdle { content = { androidx.compose.runtime.key(key) { c() } } }; shoot("switch-$key") }
        QeftoLang.set(compose.activity, Lang.Bangla)
        for ((key, c) in linkedMapOf<String, @androidx.compose.runtime.Composable () -> Unit>("data" to { DataPage(known("three"), book, {}, {}) }, "setup" to { SetupPage(known("three"), SwitchState(), {}, {}) }, "settings" to { SwitchSettingsPage(book, {}, {}) })) { compose.runOnIdle { content = { androidx.compose.runtime.key(key + "bn") { c() } } }; shoot("switch-bn-$key") }
    }
    private val people = listOf("Landlord" to "01711 111111", "Gas" to "01722 222222", "Nadia 2" to "01733 333333", "Farhana Akter" to "01744 444444").map { (n, t) -> Person(listOf(Person.Part(if (n == "Gas") "com.android.sim" else "", listOf(ContactRow(Person.NAME, mapOf(1 to n)), ContactRow(Person.PHONE, mapOf(1 to t))), emptyList())), false) }

    @Test fun lookAtThePhone() {
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look)) {
                Column(Modifier.fillMaxSize().qeftoBackdrop().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassPanel { PhoneAround(three, rim = { 0.6f }) }
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        PhoneFigure({ 1f }, pose = PhonePose.Copy, ghost = true)
                        PhoneFigure({ if (it.ordinal < 2) 1f else if (it == Piece.Calls) 0.5f else 0f }, pose = PhonePose.New, rim = { 1f }, up = setOf(Piece.Calls), lift = { 1f })
                    }
                }
            }
        }
        for (key in listOf("jade", "light", "cobalt", "murano")) { compose.runOnIdle { look = key }; shoot("switch-phone-$key") }
    }
}
