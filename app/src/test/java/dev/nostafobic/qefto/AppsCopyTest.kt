package dev.nostafobic.qefto

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudDamagedException
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.files.ApkInstaller
import dev.nostafobic.qefto.files.InstalledApp
import dev.nostafobic.qefto.phonecopy.AppDoor
import dev.nostafobic.qefto.phonecopy.AppEntry
import dev.nostafobic.qefto.phonecopy.AppFile
import dev.nostafobic.qefto.phonecopy.AppFiles
import dev.nostafobic.qefto.phonecopy.AppsBack
import dev.nostafobic.qefto.phonecopy.AppsCopy
import dev.nostafobic.qefto.phonecopy.AppsFile
import dev.nostafobic.qefto.phonecopy.CheckId
import dev.nostafobic.qefto.phonecopy.Checkup
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.Facts
import dev.nostafobic.qefto.phonecopy.Fix
import dev.nostafobic.qefto.phonecopy.Known
import dev.nostafobic.qefto.phonecopy.Looked
import dev.nostafobic.qefto.phonecopy.Mark
import dev.nostafobic.qefto.phonecopy.PhoneCopy
import dev.nostafobic.qefto.phonecopy.PhoneFacts
import dev.nostafobic.qefto.phonecopy.PhoneSets
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.Standing
import dev.nostafobic.qefto.phonecopy.SwitchBook
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * 3.0.0 (docs/v3/05-apps.md › Done when): twenty apps, some in several parts, are saved and installed again on a clean phone, and
 * one from a store isn't sent twice in a month. Against a channel in memory and a stand-in for Android's installer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppsCopyTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val channel = MemoryChannel()
    private val cloud = CloudEngine(channel, CloudCrypto.randomKey(), File(context.cacheDir, "up").apply { mkdirs() })
    private var now = 1_800_000_000_000L
    private val before = PhoneCopy.sources
    private val doorBefore = AppsBack.door
    private val play = "com.android.vending"

    @Before fun start() { SwitchBook.resetForTest(context); AppFiles.forgetAsked(); PhoneCopy.sources = listOf(AppsCopy); AppsCopy.forgetForTest(); AppsBack.breath = 0 }
    @After fun end() { PhoneCopy.sources = before; AppsBack.setForTest(null); AppsBack.door = doorBefore; AppsBack.breath = 1_400; SwitchBook.resetForTest(context) }

    /** An app on this phone: its file is its name and version, its parts too. */
    private fun app(pkg: String, label: String = pkg.substringAfterLast('.'), version: Int = 1, store: String? = play, parts: Int = 0, system: Boolean = false, since: Long = now - 1_000, signed: String = "", icon: Boolean = true) {
        val dir = File(context.cacheDir, "phone/$pkg-$version").apply { mkdirs() }
        fun file(name: String) = File(dir, name).apply { writeBytes("$pkg $version $name ".repeat(400).toByteArray()) }
        val info = PackageInfo().apply {
            if (signed.isNotEmpty()) signingInfo = org.robolectric.shadow.api.Shadow.newInstanceOf(android.content.pm.SigningInfo::class.java).also { shadowOf(it).setSignatures(arrayOf(android.content.pm.Signature(signed.toByteArray()))) }
            packageName = pkg; versionName = "$version.0"; longVersionCode = version.toLong(); firstInstallTime = since; lastUpdateTime = since
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg; nonLocalizedLabel = label; sourceDir = file("base.apk").path; publicSourceDir = sourceDir
                splitSourceDirs = (1..parts).map { file("split_config.$it.apk").path }.toTypedArray().takeIf { it.isNotEmpty() }
                flags = if (system) ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP else 0
            }
        }
        val pm = shadowOf(context.packageManager)
        pm.installPackage(info)
        pm.setInstallSourceInfo(pkg, store, store)
        if (!icon) return
        val main = ComponentName(pkg, "$pkg.Main")
        pm.addActivityIfNotPresent(main)
        pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }
    private fun gone(pkg: String) { shadowOf(context.packageManager).let { it.removeActivity(ComponentName(pkg, "$pkg.Main")); it.removePackage(pkg) } }

    private fun list() = runBlocking { PhoneCopy.copy(context, cloud, all = true, clock = { now }) }
    private val sent = ArrayList<String>()
    private val keys = ArrayList<String>()
    private fun files(stores: Boolean, stopped: () -> Boolean = { false }) = runBlocking {
        AppFiles.send(context, cloud, { PhoneSets.apps(cloud.index, SwitchBook.get(context).id) }, stores, stopped, now) { source, parent, _ -> keys += source.source!!; cloud.upload(source, parent); sent += source.name }
    }
    private fun saved() = PhoneSets.apps(cloud.index, SwitchBook.get(context).id)
    private fun here() = runBlocking { AppsCopy.here(context) }
    private fun states() = AppsCopy.standing(here(), saved(), SwitchBook.get(context))
    private fun days(n: Long) { now += TimeUnit.DAYS.toMillis(n) }

    /** Eighteen apps: twelve from Play (four in parts), two from F-Droid, four from nowhere (two in parts); and two that came with the phone, which are in no list. */
    private fun twenty() {
        for (i in 1..12) app("store.app$i", "Store $i", parts = if (i <= 4) i else 0)
        app("foss.one", store = "org.fdroid.fdroid"); app("foss.two", store = "org.fdroid.fdroid")
        app("maker.camera", store = null, system = true); app("com.android.chrome", "Chrome", system = true)
        app("friend.chess", "Chess by a friend", store = null); app("friend.notes", "নোট", store = null, parts = 2); app("git.tool", store = "dev.some.updater"); app("git.parts", store = null, parts = 1)
    }

    @Test fun theListKeepsEveryApp() {
        twenty()
        SwitchBook.setUp(context, setOf(CopyKind.Apps))
        list()
        val id = SwitchBook.get(context).id
        fun read() = AppsFile.read(runBlocking { PhoneSets.read(cloud, PhoneSets.copies(cloud.index, id, CopyKind.Apps)[0].node) }).associateBy { it.pkg }
        assertEquals(18, read().size); assertEquals(18, SwitchBook.get(context).kinds.getValue(CopyKind.Apps).count)
        assertEquals("নোট", read().getValue("friend.notes").label); assertEquals(3, read().getValue("friend.notes").parts)
        assertEquals(play, read().getValue("store.app1").from); assertNull("it came with the phone", read()["maker.camera"]); assertFalse(read().getValue("git.tool").returns)
        days(1); list()
        assertEquals("the same apps aren't sent again", 1, PhoneSets.copies(cloud.index, id, CopyKind.Apps).size)
        gone("store.app3"); days(1); list()
        assertEquals("deleted on the phone, kept in the copy", 18, read().size); assertTrue(read().getValue("store.app3").gone > 0)
        assertEquals("but not counted", 17, SwitchBook.get(context).kinds.getValue(CopyKind.Apps).count)
        val all = read().values.toList()
        assertEquals(all.associateBy { it.pkg }, AppsFile.read(AppsFile.pack(all)).associateBy { it.pkg })
    }

    @Test fun eachAppGoesUpOnceAndAStoresAppAtMostOnceAMonth() {
        twenty()
        SwitchBook.setUp(context, setOf(CopyKind.Apps)); list()
        assertEquals("before the photos: only those nobody else has", AppFiles.Brought(4, 0, 14), files(stores = false))
        assertEquals(setOf("friend.chess", "friend.notes", "git.tool", "git.parts"), saved().map { it.pkg }.toSet())
        assertEquals("then the stores'", AppFiles.Brought(14, 0, 0), files(stores = true))
        assertEquals("what came with the phone has no file", 18, saved().size)
        assertEquals(0, SwitchBook.get(context).filesLeft)
        sent.clear(); days(1); list(); files(false); files(true)
        assertEquals("nothing twice", emptyList<String>(), sent)
        // Everything gets an update.
        app("store.app5", "Store 5", version = 2); app("friend.chess", "Chess by a friend", version = 2, store = null)
        days(1); list(); files(false); files(true)
        assertEquals("one nobody else has goes at once, a store's waits", listOf("Chess_by_a_friend-2.0.apk"), sent)
        days(28); list(); files(false); files(true)
        assertEquals(listOf("Chess_by_a_friend-2.0.apk", "Store_5-2.0.apk"), sent)
        for (v in 3..5) { app("friend.chess", "Chess by a friend", version = v, store = null); days(1); list(); files(false)
            if (v == 3) runBlocking { PhoneSets.keep(cloud, saved().first { it.pkg == "friend.chess" }.node, true) } }
        assertEquals("the last two, and the one that's kept", listOf(5L, 4L, 3L), saved().filter { it.pkg == "friend.chess" }.map { it.code })
        val kept = saved().first { it.pkg == "friend.chess" && it.kept }
        assertEquals("Chess by a friend" to "3.0", kept.label to kept.version)
    }

    @Test fun aStopAFailureAndALeftOutApp() {
        twenty()
        SwitchBook.setUp(context, setOf(CopyKind.Apps)); list()
        SwitchBook.update(context) { it.copy(appsOut = setOf("git.tool")) }
        var n = 0
        assertEquals("stopped after the second", 2, files(false, stopped = { n++ >= 2 }).saved)
        assertTrue("the next check goes on", SwitchBook.get(context).filesLeft > 0); assertTrue(PhoneCopy.anythingDue(context, now))
        assertEquals("only the third, without the one left out", 1, files(false).saved)
        channel.broken = true
        val brought = files(true)
        assertEquals(0 to 14, brought.saved to brought.failed); assertEquals("not every hour", 0, SwitchBook.get(context).filesLeft)
        assertFalse("but the copy isn't complete, so an old one may not go for it", PhoneCopy.complete(context, SwitchBook.get(context)))
        val tried = keys.takeLast(14)
        channel.broken = false; days(1); list()
        assertEquals("with the next list", 14, files(true).saved)
        assertEquals("under the names they were tried with, so one that was cut off goes on", tried, keys.takeLast(14)); assertTrue(PhoneCopy.complete(context, SwitchBook.get(context)))
        assertTrue(saved().none { it.pkg == "git.tool" })
    }

    @Test fun anAppInPartsIsOneFileThatIsTheSameEachTime() {
        val parts = listOf("base.apk" to 5_000, "split_config.arm64_v8a.apk" to 70_001, "split_config.bn.apk" to 1).map { (name, size) -> name to File(context.cacheDir, name).apply { writeBytes(ByteArray(size) { (it * 31 + size).toByte() }) } }
        val joined = AppFiles.Parts(parts)
        val bytes = joined.open().use { it.readBytes() }
        assertEquals("its size is known before", joined.size, bytes.size.toLong())
        assertArrayEquals(bytes, AppFiles.Parts(parts).open().use { it.readBytes() })
        val file = File(context.cacheDir, "one.apks").apply { writeBytes(bytes) }
        ZipFile(file).use { zip -> for ((name, part) in parts) assertArrayEquals(name, part.readBytes(), zip.getInputStream(zip.getEntry(name)).readBytes()) }
        assertEquals("what Qefto's installer reads, the base first", parts.map { it.first }, ApkInstaller.parts(file))
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip -> assertEquals(3, generateSequence { zip.nextEntry }.onEach { zip.readBytes() }.count()) }
        joined.open().let { it.read(); it.close(); assertEquals("nothing more after a stop", -1, it.read(ByteArray(10))) }
    }

    // ---- Back on a clean phone -----------------------------------------------------------------------------------------------

    private inner class CleanPhone(val stores: Set<String>) : AppDoor {
        val installed = LinkedHashMap<String, ByteArray>()
        val opened = ArrayList<String>()
        var may = true
        var answer: (String) -> String? = { null }
        var sign: (File, String) -> String? = { _, _ -> "" }
        override fun installed(context: Context, pkg: String) = pkg in installed
        override fun store(context: Context, pkg: String) = pkg in stores
        override fun openStore(context: Context, store: String, pkg: String): Boolean { opened += pkg; if (!pkg.endsWith("app7")) installed[pkg] = ByteArray(0); AppsBack.left(); Thread { Thread.sleep(5); AppsBack.back() }.start(); return true }
        override fun allowed(context: Context) = may
        override suspend fun fetch(context: Context, file: AppFile, progress: (Float) -> Unit): File = File(context.cacheDir, "back-${file.pkg}").apply { outputStream().use { cloud.download(file.node, it) } }
        override fun signature(context: Context, file: File, pkg: String) = sign(file, pkg)
        override suspend fun install(context: Context, file: File, name: String): String? = answer(name).also { if (it == null) installed[file.name.removePrefix("back-")] = file.readBytes() }
    }

    private fun bring(door: CleanPhone): AppsBack.Going {
        val list = AppsFile.read(runBlocking { PhoneSets.read(cloud, PhoneSets.copies(cloud.index, SwitchBook.get(context).id, CopyKind.Apps)[0].node) })
        AppsBack.door = door
        AppsBack.start(context, list.filter { !it.own }.map { e -> AppsBack.One(e, AppsBack.way(context, e, saved().filter { it.pkg == e.pkg })) })
        return over()
    }
    private fun over() = runBlocking { withTimeout(20_000) { AppsBack.current.first { it == null || it.finished }!! } }

    @Test fun twentyAppsComeBackOnACleanPhone() {
        twenty(); SwitchBook.setUp(context, setOf(CopyKind.Apps)); list(); files(false); files(true)
        val clean = CleanPhone(setOf(play))
        val end = bring(clean)
        assertEquals("from Play where it's Play's, from their files the others", 12, clean.opened.size)
        assertEquals(17, end.here)
        assertEquals("one Play didn't bring yet is named", listOf("store.app7"), end.all.filter { it.at == AppsBack.At.Coming }.map { it.entry.pkg })
        assertEquals("byte for byte", "friend.chess 1 base.apk ".repeat(400), String(clean.installed.getValue("friend.chess")))
        val parts = File(context.cacheDir, "notes.apks").apply { writeBytes(clean.installed.getValue("friend.notes")) }
        assertEquals(listOf("base.apk", "split_config.1.apk", "split_config.2.apk"), ApkInstaller.parts(parts))
        assertTrue("nothing stays behind in the cache", context.cacheDir.listFiles()!!.none { it.name.startsWith("back-") })
        clean.installed["store.app7"] = ByteArray(0); AppsBack.look(context)
        assertEquals("it arrived a little later", 18, AppsBack.current.value!!.here)
        // A phone without any store: everything from its file.
        val bare = CleanPhone(emptySet())
        assertEquals(18, bring(bare).here); assertEquals(0, bare.opened.size)
        // A second time there's nothing to do.
        assertEquals(18, bring(bare).here)
    }

    @Test fun whatDoesntComeBackSaysWhy() {
        for (n in listOf("a", "b", "c", "d")) app("friend.$n", n.uppercase(), store = null); app("friend.lost", "Lost", store = null); app("com.android.chrome", "Chrome")
        SwitchBook.setUp(context, setOf(CopyKind.Apps)); list()
        SwitchBook.update(context) { it.copy(appsOut = setOf("friend.lost")) }; files(false); files(true)
        assertTrue("never as a file", saved().none { it.pkg == "com.android.chrome" })
        val clean = CleanPhone(emptySet())
        clean.sign = { _, pkg -> if (pkg == "friend.b") null else "" }
        clean.answer = { if (it == "C") "Install cancelled." else null }
        val end = bring(clean).all.associateBy { it.entry.label }
        assertEquals(mapOf("A" to "", "B" to "Its file is damaged", "C" to "Install cancelled.", "D" to "", "Lost" to AppsBack.NO_WAY, "Chrome" to AppsBack.NO_WAY), end.mapValues { it.value.why })
        // Signed by somebody else than when it was saved.
        val one = saved().first { it.pkg == "friend.a" }.copy(sign = "aaaa")
        clean.installed.clear(); clean.sign = { _, _ -> "bbbb" }
        AppsBack.start(context, listOf(AppsBack.One(AppEntry("friend.a", "A", "1", 1), AppsBack.Way.File(one))))
        assertEquals("Its file isn't the one that was saved", over().all.single().why); assertTrue(clean.installed.isEmpty())
        assertTrue(CloudDamagedException("x").let { dev.nostafobic.qefto.phonecopy.CheckRun.damaged(it) })
    }

    /** Somebody begins anew just as an app is through: the run that ends writes nothing into the new one, or an app there would count as done and never come. */
    @Test fun aRunThatWasReplacedLeavesTheNextOneAlone() {
        val apps = (1..4).map { AppEntry("made.app$it", "App $it", "1", 1) }; val came = java.util.Collections.synchronizedList(ArrayList<String>()); val told = java.util.Collections.synchronizedList(ArrayList<String>())
        fun one(a: AppEntry) = AppsBack.One(a, AppsBack.Way.File(AppFile(dev.nostafobic.qefto.cloud.CloudNode(a.pkg, "", a.pkg, folder = false, encrypted = true), "x", a.pkg, 1, "", 1)))
        val over = java.util.concurrent.CountDownLatch(1)
        AppsBack.door = object : AppDoor {
            override fun installed(context: Context, pkg: String) = pkg in came
            override fun store(context: Context, pkg: String) = false
            override fun openStore(context: Context, store: String, pkg: String) = false
            override fun allowed(context: Context) = true
            // The next run's first file comes only after the old run had all the time it wants.
            override suspend fun fetch(context: Context, file: AppFile, progress: (Float) -> Unit): File { if (file.pkg == "made.app3") { over.await(); Thread.sleep(300) }; return File.createTempFile("back-", "." + file.pkg) }
            override fun signature(context: Context, file: File, pkg: String) = ""
            override suspend fun install(context: Context, file: File, name: String): String? {
                came += "made.app" + name.takeLast(1); return null
            }
        }
        // As the second of the first run is told, another run takes its place; the first one still has its last step to do.
        AppsBack.start(context, listOf(one(apps[0]), one(apps[1]))) { if (it.entry.label == "App 2") { AppsBack.start(context, listOf(one(apps[2]), one(apps[3]))) { told += it.entry.label }; over.countDown() } }
        runBlocking { withTimeout(20_000) { AppsBack.current.first { g -> g != null && g.all.size == 2 && g.all[0].entry.label == "App 3" && g.finished } } }
        assertEquals("none of the new run was skipped", setOf("made.app1", "made.app2", "made.app3", "made.app4"), came.toSet()); assertEquals(listOf("App 3", "App 4"), told.toList())
    }

    /** Android opens nothing for an app that's behind another: it waits until somebody looks, and isn't called done. */
    @Test fun nothingIsAskedWhileNobodyLooks() {
        app("store.one"); app("friend.two", "Two", store = null)
        SwitchBook.setUp(context, setOf(CopyKind.Apps)); list(); files(false)
        val clean = CleanPhone(setOf(play)); AppsBack.door = clean
        runBlocking { withTimeout(20_000) {
            AppsBack.behind()
            AppsBack.start(context, here().map { (_, e) -> AppsBack.One(e, AppsBack.way(context, e, saved().filter { it.pkg == e.pkg })) }, tapped = false)
            AppsBack.current.first { it!!.one?.at == AppsBack.At.Fetching }; kotlinx.coroutines.delay(150)
            assertTrue(clean.installed.isEmpty() && clean.opened.isEmpty())
            AppsBack.back()
        } }
        assertEquals(2, over().here); assertEquals(listOf("store.one"), clean.opened)
    }

    @Test fun itWaitsForAYesForAPauseAndForAnAnswerThatNeverComes() {
        for (n in listOf("a", "b", "c")) app("friend.$n", n.uppercase(), store = null)
        SwitchBook.setUp(context, setOf(CopyKind.Apps)); list(); files(false)
        val clean = CleanPhone(emptySet()).apply { may = false }
        AppsBack.door = object : AppDoor by clean { override suspend fun install(context: Context, file: File, name: String): String? = if (name == "B") kotlinx.coroutines.awaitCancellation() else clean.install(context, file, name) }
        runBlocking { withTimeout(20_000) {
            AppsBack.start(context, here().map { (_, e) -> AppsBack.One(e, AppsBack.way(context, e, saved().filter { it.pkg == e.pkg })) })
            AppsBack.current.first { it!!.permission }; assertTrue(clean.installed.isEmpty())
            clean.may = true; AppsBack.goOn()
            AppsBack.current.first { it!!.one?.entry?.label == "B" && it.one?.at == AppsBack.At.Asking }
            AppsBack.pause(); AppsBack.skip()
            AppsBack.current.first { it!!.all[1].at == AppsBack.At.Failed }; kotlinx.coroutines.delay(50)
            assertEquals("paused: the third isn't asked about", AppsBack.At.Waiting, AppsBack.current.value!!.all[2].at)
            AppsBack.goOn()
        } }
        assertEquals(listOf("", "You skipped it", ""), over().all.map { it.why })
    }

    // ---- What came with the phone (N-456) ----------------------------------------------------------------------------------

    @Test fun whatCameWithThePhoneIsInNoListAlsoWhenItCanBeDeleted() {
        twenty()
        app("maker.settings", store = null, system = true, signed = "the maker", icon = false)
        // Removable apps of the maker's own: no mark of Android's, but the maker's signature; its own store brings them up to date.
        app("maker.recorder", store = null, signed = "the maker"); app("maker.notes", store = "com.heytap.market", signed = "the maker")
        // The maker's, but got from Play by hand; and someone else's from the maker's store.
        app("maker.game", signed = "the maker"); app("some.bank", store = "com.heytap.market", signed = "a bank")
        SwitchBook.setUp(context, setOf(CopyKind.Apps)); list(); files(true)
        val listed = here().map { it.first.pkg }.toSet()
        for (pkg in listOf("maker.camera", "com.android.chrome", "maker.recorder", "maker.notes", "maker.settings")) { assertFalse(pkg, pkg in listed); assertTrue(pkg, saved().none { it.pkg == pkg }) }
        assertTrue("maker.game" in listed); assertTrue("some.bank" in listed); assertEquals(20, listed.size)
        assertTrue(states().none { it.entry.own })
    }

    /** rc1 saved files of them, and they'd stay in the cloud in no list (N-458). */
    @Test fun whatAnEarlierVersionSavedOfThemGoes() {
        twenty(); app("maker.recorder", store = null, signed = "the maker"); app("maker.notes", store = null, signed = "the maker")
        SwitchBook.setUp(context, setOf(CopyKind.Apps)); list(); files(false); files(true)
        val id = SwitchBook.get(context).id
        // As rc1 left them: for it they were the user's own.
        assertEquals(20, saved().size)
        app("maker.settings", store = null, system = true, signed = "the maker", icon = false); AppsCopy.forgetForTest()
        runBlocking { PhoneSets.keep(cloud, saved().first { it.pkg == "maker.notes" }.node, true) }
        gone("friend.chess"); here()
        assertTrue("maker.recorder" in AppsCopy.own)
        assertEquals("only what nobody kept", 1, runBlocking { PhoneSets.dropApps(cloud, id, AppsCopy.own) })
        assertEquals(19, saved().size); assertTrue(saved().none { it.pkg == "maker.recorder" }); assertTrue(saved().any { it.pkg == "maker.notes" })
        assertTrue("someone's own app that's gone from the phone stays", saved().any { it.pkg == "friend.chess" })
        assertEquals("another phone's stay", 0, runBlocking { PhoneSets.dropApps(cloud, "another", AppsCopy.own) })
    }

    @Test fun whatAnEarlierVersionListedOfThemIsntCalledGone() {
        val before = listOf(AppEntry("maker.camera", "Camera", "1", 1, "", own = true), AppEntry("maker.recorder", "Recorder", "1", 1, ""), AppEntry("old.game", "Game", "1", 1, play))
        val after = AppsFile.merged(before, listOf(AppEntry("store.app1", "Store 1", "1", 1, play)), now, own = setOf("maker.recorder"))
        assertEquals(listOf("store.app1", "old.game"), after.map { it.pkg }); assertEquals(listOf(0L, now), after.map { it.gone })
    }

    /** Many keyboards have no icon; only they are looked for without one. */
    @Test fun aKeyboardWithoutAnIconIsListed() {
        app("keys.ridmik", "Keyboard", store = null, icon = false); app("some.helper", store = null, icon = false)
        val service = ComponentName("keys.ridmik", "keys.ridmik.Typing")
        shadowOf(context.packageManager).let { pm -> pm.addServiceIfNotPresent(service); pm.addIntentFilterForService(service, IntentFilter(android.view.inputmethod.InputMethod.SERVICE_INTERFACE)) }
        assertEquals(listOf("keys.ridmik"), here().map { it.first.pkg })
        assertTrue("Files lists what has an icon, as before", runBlocking { dev.nostafobic.qefto.files.AppBackup.apps(context, system = false) }.none { it.pkg == "keys.ridmik" })
    }

    // ---- What may be called safe ---------------------------------------------------------------------------------------------

    private fun known() = states().let { apps -> val book = SwitchBook.get(context)
        Known(Facts(now, pieces = mapOf(Piece.Apps to PhoneFacts.appFacts(apps, book)), lastRun = now, apart = apps.count { it.out && it.missing }), apps = apps) }
    private fun check() = Checkup.check(CheckId.Apps, known(), SwitchBook.get(context), Looked(now), now, { true }, setOf(CopyKind.Apps))!!.let { Triple(it.mark, it.words, it.fix) }

    @Test fun anAppCountsOnlyWhenSomethingBringsItBack() {
        twenty(); SwitchBook.setUp(context, setOf(CopyKind.Apps))
        assertEquals("nothing copied yet", Triple(Mark.Not, "Not in the copy yet", Fix.Copy), check()); assertEquals(0, known().facts.pieces.getValue(Piece.Apps).safe)
        list()
        assertEquals("a store's app is safe with the list, the other four aren't", 14 to 18, known().facts.pieces.getValue(Piece.Apps).let { it.safe to it.total })
        assertEquals(Triple(Mark.Not, "4 not from a store, not saved", Fix.Save), check())
        files(false)
        assertEquals(1f, Standing.part(known().facts, Piece.Apps), 0f); assertEquals(Triple(Mark.Safe, "18 · all safe", null), check())
        now += 1_000; app("new.game", "New game", since = now)
        assertEquals("Home waits for the next list, the checkup names it", 18, known().facts.pieces.getValue(Piece.Apps).total); assertEquals(Triple(Mark.Not, "1 app isn't on the list yet", Fix.Copy), check())
        now += 1_000; app("friend.new", "Old scanner", store = null, since = now - 500); list()
        assertEquals(Triple(Mark.Not, "Old scanner isn't from a store, and isn't saved", Fix.Save), check())
        SwitchBook.update(context) { it.copy(appsOut = setOf("friend.new", "store.app1")) }
        assertEquals("left out: named, never plain safe", Triple(Mark.Out, "Old scanner is left out", null), check())
        val says = Standing.say(known().facts.copy(pieces = Piece.entries.associateWith { p -> known().facts.pieces[p] ?: dev.nostafobic.qefto.phonecopy.PieceFacts(3, 3, last = now) }), "today")
        assertEquals("Everything you chose is safe" to "Left out: 1 app", says.big to says.small); assertFalse("the case stays open", says.closed)
        gone("friend.chess")
        assertTrue("gone from the phone, still in the copy", states().single { it.pkg == "friend.chess" }.let { it.app == null && it.safe && it.entry.label == "Chess by a friend" })
    }

    @Test fun whatIsAStore() {
        val e = AppEntry("x", "X", "1", 1)
        assertFalse(e.returns); assertFalse(AppEntry("x", "X", "1", 1, from = "com.google.android.packageinstaller").returns); assertTrue(AppEntry("x", "X", "1", 1, from = "com.aurora.store").returns)
        AppsBack.door = CleanPhone(setOf(play))
        assertEquals("Play has what the Aurora Store brought", AppsBack.Way.Store(play), AppsBack.way(context, AppEntry("x", "X", "1", 1, from = "com.aurora.store"), emptyList()))
        assertEquals("F-Droid isn't on this phone", AppsBack.Way.None, AppsBack.way(context, AppEntry("x", "X", "1", 1, from = "org.fdroid.fdroid"), emptyList()))
    }
}
