package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.cloud.resume
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.files.ApkInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** What installing apps again asks of the phone; another one in tests. */
internal interface AppDoor {
    fun installed(context: Context, pkg: String): Boolean
    /** Whether the store [pkg] is on this phone. */
    fun store(context: Context, pkg: String): Boolean
    /** Opens [pkg]'s page in [store]; false where it doesn't open. */
    fun openStore(context: Context, store: String, pkg: String): Boolean
    /** Whether Android lets Qefto ask for an install. */
    fun allowed(context: Context): Boolean
    suspend fun fetch(context: Context, file: AppFile, progress: (Float) -> Unit): File
    /** Who signed the app in [file], or null where it isn't a whole one. */
    fun signature(context: Context, file: File, pkg: String): String?
    /** Asks Android to install it; returns once the person has answered: null when it's there, or why it isn't. */
    suspend fun install(context: Context, file: File, name: String): String?
}

/**
 * Installing apps again (docs/v3/05-apps.md › Installing again), one after another: from the store it came from when that's on
 * this phone, from its saved file otherwise. Android asks for each; the next one comes by itself, so each is one tap. Nobody is
 * hurried: [pause] holds it, leaving the page holds it, and what's done stays done.
 */
internal object AppsBack {
    sealed interface Way {
        data class Store(val from: String) : Way
        data class File(val file: AppFile) : Way
        data object None : Way
    }

    enum class At { Waiting, Fetching, Asking, Opened, Coming, Here, Failed }

    /** One app on its way. [why]: words kept in English, told in the person's language. */
    @Immutable
    data class One(val entry: AppEntry, val way: Way, val at: At = At.Waiting, val why: String = "", val part: Float = 0f) {
        val over: Boolean get() = at == At.Here || at == At.Failed || at == At.Coming
    }

    @Immutable
    data class Going(val all: List<One>, val now: Int = 0, val paused: Boolean = false,
        /** Android has to be asked first whether Qefto may install apps at all. */ val permission: Boolean = false,
        /** Which start it belongs to: a run that's being ended must not write into the next one's. */ internal val run: Long = 0L) {
        val one: One? get() = all.getOrNull(now)
        val done: Int get() = all.count { it.over }
        val here: Int get() = all.count { it.at == At.Here }
        val finished: Boolean get() = all.all { it.over }
    }

    internal val CHANGED = msg("Its file isn't the one that was saved")
    internal val DAMAGED = msg("Its file is damaged")
    internal val AWAY = msg("Its file couldn't be fetched")
    internal val NO_WAY = msg("It isn't in a store on this phone, and no file of it was saved")
    internal val NO_PAGE = msg("Its store didn't open")
    internal val NOT_YET = msg("Not installed yet")
    internal val SKIPPED = msg("You skipped it")

    private val going = MutableStateFlow<Going?>(null)
    val current: StateFlow<Going?> = going.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** The last run's work, also after it was stopped. */
    @Volatile private var job: Job? = null
    private val runs = java.util.concurrent.atomic.AtomicLong()
    internal var door: AppDoor = PhoneDoor

    /** How long the next one is named before its store opens, so that "Pause" can be reached. */
    internal var breath = 1_400L

    /** [own]: its file first, where there is one: without the internet no store can help. */
    fun way(context: Context, entry: AppEntry, files: List<AppFile>, own: Boolean = false): Way {
        val newest = files.maxByOrNull { it.at }
        return when {
            own && newest != null -> Way.File(newest)
            Stores.name(entry.from) != null && door.store(context, entry.from) -> Way.Store(entry.from)
            entry.pkg in Stores.only -> if (door.store(context, Stores.PLAY)) Way.Store(Stores.PLAY) else Way.None
            newest != null -> Way.File(newest)
            // Play's apps are the same whoever brought them: a shop that only passes them on may be missing here.
            entry.from == "com.aurora.store" && door.store(context, Stores.PLAY) -> Way.Store(Stores.PLAY)
            else -> Way.None
        }
    }

    /**
     * Begins with [all], the files first: they go by themselves but for one tap. Each one that's over is told to [each].
     * [tapped]: somebody just asked for it, so the first one opens at once; else it's named first, as the others are.
     */
    fun start(context: Context, all: List<One>, tapped: Boolean = true, each: (One) -> Unit = {}) {
        val old = job
        old?.cancel()
        atOnce = tapped
        val id = runs.incrementAndGet()
        going.value = Going(all.sortedBy { it.way !is Way.File }, run = id)
        job = scope.launch {
            // One at a time: the one before puts its files away first, which have the same names.
            old?.join()
            try { run(context.applicationContext, id, each) } catch (e: CancellationException) { throw e } catch (e: Exception) { QeftoLog.w("switch", "Installing stopped: ${e.javaClass.simpleName}"); own(id) { it.copy(paused = true) } }
        }
    }

    fun stop() { job?.cancel(); going.value = null }
    fun pause() = going.update { it?.copy(paused = true) }
    fun goOn() { going.update { it?.copy(paused = false, permission = false) } }

    @Volatile private var atOnce = true

    /** The page went away (a store's came over it) and is back. */
    @Volatile private var away = false
    private val backs = MutableStateFlow(0)
    /** Whether its page is in front: Android lets nobody open a store or ask about an install from behind, and nobody would see it. */
    private val front = MutableStateFlow(true)
    fun left() { away = true; front.value = false }
    fun back() { front.value = true; if (away) { away = false; backs.update { it + 1 } } }
    /** Nobody is looking: it waits for its page. */
    fun behind() { front.value = false }

    /** Goes on without waiting for Android's answer about this one: its question may be gone from the screen. */
    fun skip() { skips.update { it + 1 }; backs.update { it + 1 } }
    private val skips = MutableStateFlow(0)
    /** [before]: how often it was tapped before the question was on screen, so that a quick tap isn't lost. */
    private suspend fun orSkipped(before: Int, ask: suspend () -> String?): String? = coroutineScope {
        val answer = async { ask() }
        val watch = launch { skips.first { it > before }; answer.cancel() }
        try { answer.await() } catch (e: CancellationException) { if (!isActive) throw e; SKIPPED } finally { watch.cancel() }
    }

    /** Changes what run [id] shows; nothing where another one has taken its place. */
    private fun own(id: Long, change: (Going) -> Going) = going.update { g -> if (g?.run == id) change(g) else g }
    private suspend fun unpaused() = going.first { it == null || !it.paused }
    /** Not held, and seen. */
    private suspend fun ready() { do { unpaused(); front.first { it } } while (going.value?.paused == true) }

    private suspend fun run(context: Context, id: Long, each: (One) -> Unit = {}) = coroutineScope {
        fun mine() = going.value?.takeIf { it.run == id }
        fun set(i: Int, change: (One) -> One) = own(id) { g -> g.copy(all = g.all.mapIndexed { n, one -> if (n == i) change(one) else one }) }
        val fetched = HashMap<Int, Deferred<Result<File>>>()
        fun fetch(i: Int, file: AppFile) = fetched.getOrPut(i) { async(Dispatchers.IO) { runCatching { door.fetch(context, file) { p -> set(i) { it.copy(part = p) } } } } }
        val n = mine()?.all?.size ?: return@coroutineScope
        try { for (i in 0 until n) {
            unpaused()
            own(id) { it.copy(now = i) }
            val one = mine()?.all?.getOrNull(i) ?: break
            if (one.over) continue
            // Told before it shows: whoever waits for the last one goes on at once, and would miss how it came out.
            fun over(at: At, why: String = "") { ensureActive(); each(one.copy(at = at, why = why, part = 1f)); set(i) { it.copy(at = at, why = why, part = 1f) } }
            if (door.installed(context, one.entry.pkg)) { over(At.Here); continue }
            when (val way = one.way) {
                Way.None -> over(At.Failed, NO_WAY)
                is Way.File -> {
                    set(i) { it.copy(at = At.Fetching) }
                    val got = fetch(i, way.file).await()
                    // The one after it comes down while this one is being asked about.
                    mine()?.all?.withIndex()?.firstOrNull { (k, o) -> k > i && !o.over && o.way is Way.File }?.let { (k, o) -> fetch(k, (o.way as Way.File).file) }
                    val file = got.getOrElse { e -> if (e is CancellationException) throw e; over(At.Failed, if (e is Exception && CheckRun.damaged(e)) DAMAGED else AWAY); null } ?: continue
                    try {
                        val sign = withContext(Dispatchers.IO) { door.signature(context, file, one.entry.pkg) }
                        if (sign == null) { over(At.Failed, DAMAGED); continue }
                        if (way.file.sign.isNotEmpty() && sign != way.file.sign) { over(At.Failed, CHANGED); continue }
                        while (!door.allowed(context)) { own(id) { it.copy(paused = true, permission = true) }; unpaused() }
                        ready()
                        val taps = skips.value
                        set(i) { it.copy(at = At.Asking) }
                        val why = orSkipped(taps) { door.install(context, file, one.entry.label) }
                        if (why == null || door.installed(context, one.entry.pkg)) over(At.Here) else over(At.Failed, why)
                    } finally { file.delete() }
                }
                is Way.Store -> {
                    // Named before it opens, unless somebody just tapped for it.
                    if (i > 0 || !atOnce) { ready(); delay(breath) }
                    ready()
                    val before = backs.value
                    if (!door.openStore(context, way.from, one.entry.pkg)) { over(At.Failed, NO_PAGE); continue }
                    set(i) { it.copy(at = At.Opened) }
                    backs.first { it > before }
                    over(if (door.installed(context, one.entry.pkg)) At.Here else At.Coming, NOT_YET)
                }
            }
        } } finally { fetched.values.forEach { f -> f.cancel(); if (f.isCompleted && !f.isCancelled) runCatching { f.getCompleted().getOrNull()?.delete() } } }
    }

    /** Looks again at those a store was bringing: some arrive minutes later. */
    fun look(context: Context) = going.update { g -> g?.copy(all = g.all.map { if (it.at == At.Coming && door.installed(context, it.entry.pkg)) it.copy(at = At.Here, why = "") else it }) }

    internal fun setForTest(now: Going?) { job?.cancel(); going.value = now; away = false; front.value = true }
}

/** Android's own way for all of it. */
private object PhoneDoor : AppDoor {
    override fun installed(context: Context, pkg: String) = runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    override fun store(context: Context, pkg: String) = installed(context, pkg)

    override fun openStore(context: Context, store: String, pkg: String): Boolean =
        listOf("market://details?id=$pkg", if (store == "com.sec.android.app.samsungapps") "samsungapps://ProductDetail/$pkg" else "https://f-droid.org/packages/$pkg/").any { at ->
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(at)).setPackage(store).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }

    override fun allowed(context: Context) = ApkInstaller.allowed(context)

    private fun down(context: Context, file: AppFile) = File(File(context.cacheDir, "apps-back").apply { mkdirs() }, "${file.pkg}.${file.node.name.substringAfterLast('.')}")

    override suspend fun fetch(context: Context, file: AppFile, progress: (Float) -> Unit): File {
        EmergencyOpen.now?.takeIf { it.holds(file.node) }?.let { from ->
            val to = down(context, file)
            try { to.outputStream().use { out -> from.read(file.node, out) { done, of -> if (of > 0) progress(done / of.toFloat()) } } } catch (e: Throwable) { to.delete(); throw e }
            return to
        }
        val cloud = CloudAccounts.all(context).map { Cloud.of(context, it) }.firstOrNull { it.knownIndex()?.get(file.node.id) != null } ?: throw IOException()
        cloud.resume()
        if (!cloud.awaitReady(60_000)) throw IOException()
        val engine = cloud.engine ?: throw IOException()
        val to = down(context, file)
        try { to.outputStream().use { out -> engine.download(file.node, out) { done, of -> if (of > 0) progress(done / of.toFloat()) } } }
        catch (e: Throwable) { to.delete(); throw e }
        return to
    }

    override fun signature(context: Context, file: File, pkg: String): String? {
        val base = if (file.extension == "apk") file else File(file.path + ".base.apk").also { to ->
            runCatching { ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("base.apk")).use { from -> to.outputStream().use { from.copyTo(it) } } } }.onFailure { to.delete(); return null }
        }
        return try { context.packageManager.getPackageArchiveInfo(base.path, PackageManager.GET_SIGNING_CERTIFICATES)?.takeIf { it.packageName == pkg }?.let { AppsCopy.signature(it) } }
        finally { if (base != file) base.delete() }
    }

    override suspend fun install(context: Context, file: File, name: String): String? {
        ApkInstaller.clear()
        try { ApkInstaller.install(context, file, name) } catch (e: CancellationException) { throw e } catch (e: Exception) { return (ApkInstaller.status.value as? ApkInstaller.State.Failed)?.message ?: e.message.orEmpty() }
        return when (val end = ApkInstaller.status.first { it is ApkInstaller.State.Done || it is ApkInstaller.State.Failed }) { is ApkInstaller.State.Failed -> end.message; else -> null }
    }
}

