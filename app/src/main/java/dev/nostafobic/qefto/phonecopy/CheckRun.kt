package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudDamagedException
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudNode
import dev.nostafobic.qefto.cloud.WayBack
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.cloud.lockMark
import dev.nostafobic.qefto.cloud.named
import dev.nostafobic.qefto.cloud.resume
import dev.nostafobic.qefto.cloud.wayBack
import dev.nostafobic.qefto.files.AppBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.OutputStream
import java.security.GeneralSecurityException
import kotlin.coroutines.coroutineContext

/** The phone's and the cloud's side of a checkup; another one in tests. */
internal interface CheckSource {
    /** The accounts that hold something of this phone. */
    fun holders(context: Context): List<Holder>
    /** The engine of [account], awake, or null where it can't be reached. */
    suspend fun engine(context: Context, account: String): CloudEngine?
    suspend fun wayBack(context: Context, account: String): WayBack?
    /** Without the internet there's nothing to wait for: what asks the cloud says so at once. */
    fun online(context: Context): Boolean
    suspend fun look(context: Context, /** Gets how many of a piece are compared, of how many, and how many of them are safe. */ tell: (Piece, Int, Int, Int) -> Unit): Known
}

/**
 * Runs the checkup (docs/v3/03-checkup.md): one check after another, each as long as its real work, and never shorter than it
 * takes to read what it says. It only reads; leaving the page stops it.
 */
object CheckRun {
    /** A check can be read in this time; a faster one waits for it, a slower one doesn't wait at all. */
    const val LEAST_MS = 1_100L

    /** What the page shows meanwhile: the checks, which one is on ([at]), how many of its things are really done, and how those before it came out. */
    @Immutable
    data class Going(val ids: List<CheckId>, val at: Int = 0, val done: Int = 0, val of: Int = 0, val marks: List<Mark> = emptyList(),
        /** How full each tile has become; one that hasn't been checked yet is empty. */
        val full: Map<Piece, Float> = emptyMap())

    private val going = MutableStateFlow<Going?>(null)
    val current: StateFlow<Going?> = going.asStateFlow()
    private val found = MutableStateFlow<Looked?>(null)
    /** What the last checkup found, until the app is closed; null before the first. */
    val last: StateFlow<Looked?> = found.asStateFlow()

    private val NOTHING = Known(Facts(0L))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var job: Job? = null
    internal var source: CheckSource = PhoneSource

    fun start(context: Context) {
        if (job?.isActive == true) return
        found.value = null
        going.value = Going(emptyList())
        val old = job
        job = scope.launch {
            // One that was stopped a moment ago may still be at its last step; it must not write into this one's page.
            old?.join()
            going.value = Going(emptyList())
            try { run(context.applicationContext, LEAST_MS) } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                QeftoLog.w("switch", "The checkup stopped: ${e.javaClass.simpleName}")
                // Nothing was looked at, so everything is open: never a page that waits forever, and never a good answer.
                found.value = Looked(System.currentTimeMillis())
            } finally { if (job === coroutineContext[Job]) going.value = null }
        }
    }

    /** Stops a checkup on its way. What it was looking at stays as it was. */
    fun stop() { job?.cancel(); going.value = null }

    internal suspend fun run(context: Context, least: Long): Looked = coroutineScope {
        val first = Looked(System.currentTimeMillis(), codes = codes(context), whatsapp = hasWhatsApp(context), google = installed(context, GOOGLE))
        val ids = Checkup.plan(first)
        var looked = first
        var known: Known? = null
        // One look at the phone serves several checks; each of them waits for its own part.
        val counts = MutableStateFlow<Map<Piece, Triple<Int, Int, Int>>>(emptyMap())
        val look = async { source.look(context) { piece, n, of, safe -> counts.value = counts.value + (piece to Triple(n, of, safe)) } }
        val marks = ArrayList<Mark>()
        val full = LinkedHashMap<Piece, Float>()
        for ((i, id) in ids.withIndex()) {
            val began = System.nanoTime()
            going.value = Going(ids, i, marks = marks.toList(), full = full.toMap())
            fun tell(n: Int, of: Int) { going.value?.takeIf { it.at == i }?.let { going.value = it.copy(done = n, of = of) } }
            when (id) {
                CheckId.Way -> looked = looked.copy(holders = source.holders(context))
                CheckId.Telegram -> looked = looked.copy(telegram = reach(context, looked.holders))
                CheckId.Photos, CheckId.Folders -> {
                    val piece = id.pieces.single()
                    val watch = launch { counts.collect { all -> all[piece]?.let { (n, of) -> tell(n, of) } } }
                    // The photos are through once the folders begin; the folders once the whole look is.
                    if (piece == Piece.Photos) while (!look.isCompleted && counts.value[Piece.Folders] == null) delay(30) else look.await()
                    watch.cancel()
                    counts.value[piece]?.let { (n, of) -> tell(n, of) }
                }
                CheckId.People -> looked = looked.copy(read = readBack(context, looked.holders, ::tell))
                CheckId.Apps -> look.await().facts.pieces[Piece.Apps]?.let { tell(it.total, it.total) }
                CheckId.Proof -> looked = looked.copy(proof = prove(context, looked, ::tell))
                else -> look.await()
            }
            val spent = (System.nanoTime() - began) / 1_000_000
            if (spent < least) delay(least - spent)
            // Its mark and its tile, as far as it's known now; the answer works all of them out once more.
            if (id == CheckId.Photos && !look.isCompleted) counts.value[Piece.Photos].let { c -> val part = if (c == null || c.second == 0) 1f else c.third / c.second.toFloat(); marks += if (part >= 1f) Mark.Safe else Mark.Not; full[Piece.Photos] = minOf(part, if (part >= 1f) 1f else 0.97f) }
            else {
                val now = if (i < 2) known ?: NOTHING else look.await().also { known = it }
                val check = Checkup.check(id, now, SwitchBook.get(context), looked, System.currentTimeMillis(), { k -> allowed(context, k) }, PhoneCopy.sources.mapTo(HashSet()) { it.kind })
                marks += check?.mark ?: Mark.Blind
                id.pieces.forEach { full[it] = if (check?.mark == Mark.Safe) 1f else minOf(Standing.part(now.facts, it), 0.97f) }
            }
        }
        going.value = Going(ids, ids.size, marks = marks.toList(), full = full.toMap())
        if (least > 0) delay(least * 2 / 3)
        val known2 = known ?: look.await()
        looked = looked.copy(at = System.currentTimeMillis(), photos = known2.facts.pieces[Piece.Photos]?.total ?: 0)
        found.value = looked
        val answer = Checkup.answer(checks(context, known2, looked))
        SwitchBook.update(context) { it.copy(checked = it.checked.copy(at = looked.at, open = answer.open.mapTo(LinkedHashSet()) { c -> c.id.key })) }
        QeftoLog.i("switch", "Checkup: ${answer.open.size} open, ${answer.skipped.size} skipped, ${answer.said.size} said, ${answer.safe.size} safe")
        looked
    }

    /** How every check stands now. */
    internal fun checks(context: Context, known: Known, looked: Looked, now: Long = System.currentTimeMillis(), book: SwitchState = SwitchBook.get(context)): List<Check> {
        val can = PhoneCopy.sources.mapTo(HashSet()) { it.kind }
        return Checkup.plan(looked).mapNotNull { Checkup.check(it, known, book, looked, now, { k -> allowed(context, k) }, can) }
    }

    /** What's still open of the last answer, kept as it's settled: Home counts it too ([Checkup.home]). */
    internal fun keep(context: Context, answer: Answer) {
        val open = answer.open.mapTo(LinkedHashSet<String>()) { it.id.key }
        SwitchBook.update(context) { if (it.checked.at <= 0L || it.checked.open == open) it else it.copy(checked = it.checked.copy(open = open)) }
    }

    /** Looks at some of it again: after a fix, or on "Try again". */
    suspend fun again(context: Context, vararg ids: CheckId) = withContext(Dispatchers.Default) {
        var looked = found.value ?: return@withContext
        for (id in ids) looked = when (id) {
            CheckId.Way -> looked.copy(holders = source.holders(context))
            CheckId.Telegram -> looked.copy(holders = source.holders(context)).let { it.copy(telegram = reach(context, it.holders)) }
            CheckId.People -> looked.copy(read = readBack(context, looked.holders) { _, _ -> })
            CheckId.Proof -> looked.copy(proof = prove(context, looked) { _, _ -> })
            else -> looked
        }
        found.value = looked
    }

    /**
     * The quiet part, once a day after a check got through: has something stopped being safe since the last full checkup that
     * no later copy settles by itself (a new folder, a permission taken away, no other device any more)? Only after one
     * full checkup: before that, Home says what's missing.
     */
    internal suspend fun quiet(context: Context, now: Long = System.currentTimeMillis()): List<Check> {
        val told = SwitchBook.get(context).checked
        if (told.at <= 0) return emptyList()
        val holders = source.holders(context)
        val known = source.look(context) { _, _, _, _ -> }
        val looked = Looked(now, holders, reach(context, holders), codes = codes(context), whatsapp = hasWhatsApp(context))
        val asked = setOf(CheckId.Telegram, CheckId.Folders, CheckId.WhatsApp, CheckId.People)
        return Checkup.worse(told.open, Checkup.answer(checks(context, known, looked, now).filter { it.id in asked }))
    }

    // ---- The checks that ask the cloud ----------------------------------------------------------------------------------------

    /** How long one thing may take to come from the cloud before it counts as no answer. */
    private const val PATIENCE_MS = 60_000L

    private suspend fun reach(context: Context, holders: List<Holder>): List<Reach> = source.online(context).let { on -> holders.map { Reach(it.name, if (on) source.wayBack(context, it.account) else null) } }

    private fun allowed(context: Context, kind: CopyKind) = permission(kind)?.let { granted(context, it) } ?: true

    /** Brings the newest copies of contacts and calls back and compares them with what's on the phone now. */
    internal suspend fun readBack(context: Context, holders: List<Holder>, tell: (Int, Int) -> Unit): Map<CopyKind, ReadBack> {
        val book = SwitchBook.get(context)
        val out = LinkedHashMap<CopyKind, ReadBack>()
        val kinds = listOf(CopyKind.Contacts, CopyKind.Calls).filter { it in book.on && allowed(context, it) && book.kinds[it] != null }
        val all = kinds.sumOf { book.kinds[it]?.count ?: 0 }
        var done = 0
        if (kinds.isNotEmpty() && !source.online(context)) return kinds.associateWith { ReadBack(0, state = ReadBack.State.Away) }
        val engines = if (kinds.isEmpty()) emptyList() else holders.map { source.engine(context, it.account) }
        for (kind in kinds) {
            val before = done
            out[kind] = try { withTimeoutOrNull(PATIENCE_MS) {
                // Newest first, over every account: after a move to another account a history is in both.
                val copies = engines.filterNotNull().mapNotNull { e -> PhoneSets.copies(e.index, book.id, kind).firstOrNull()?.let { e to it } }.sortedByDescending { it.second.at }
                if (copies.isEmpty()) ReadBack(0, state = if (engines.any { it == null }) ReadBack.State.Away else ReadBack.State.Damaged)
                else if (kind == CopyKind.Contacts) {
                    val then = ContactsFile.read(PhoneSets.read(copies[0].first, copies[0].second.node))
                    tell(before + then.size / 2, all)
                    val now = ContactsCopy.people(context, pictures = false)
                    ReadBack(now.size, ContactsFile.changes(then, now).first.size)
                } else {
                    val then = HashSet<String>()
                    for ((engine, copy) in copies) CallsFile.read(PhoneSets.read(engine, copy.node)).mapTo(then) { it.key }
                    val now = CallsCopy.calls(context)
                    ReadBack(now.size, now.count { it.key !in then })
                }
            } ?: ReadBack(0, state = ReadBack.State.Away) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                QeftoLog.w("switch", "The copy of ${kind.key} couldn't be read back: ${e.javaClass.simpleName}")
                ReadBack(0, state = if (damaged(e)) ReadBack.State.Damaged else ReadBack.State.Away)
            }
            // A damaged copy must be sent anew, also when nothing on the phone has changed since.
            if (out[kind]?.state == ReadBack.State.Damaged) SwitchBook.update(context) { s -> s.copy(kinds = s.kinds[kind]?.let { s.kinds + (kind to it.copy(sha = "")) } ?: s.kinds) }
            done += book.kinds[kind]?.count ?: 0
            tell(done, all)
        }
        return out
    }

    /** What can't be put down to the internet: the file itself is broken, or gone. */
    internal fun damaged(e: Exception): Boolean = e is CloudDamagedException || e is dev.nostafobic.qefto.cloud.CloudLockedException || e is GeneralSecurityException || e is org.json.JSONException || e is java.util.zip.ZipException || e is java.io.EOFException

    private const val FILES = 3
    /** What can come down within [PATIENCE_MS] on a slow line. */
    private const val BIG = 8L * 1024 * 1024
    private const val SMALL = 2L * 1024 * 1024

    /**
     * Does it really come back? Takes three files at random that are both in the cloud and, unchanged, on the phone; brings them
     * down and compares them byte for byte by their hashes. Large ones are left alone, and on mobile data only small ones are
     * taken. Where no folder is backed up, the copies read back before are the test.
     */
    internal suspend fun prove(context: Context, looked: Looked, tell: (Int, Int) -> Unit): Proof? = withContext(Dispatchers.IO) {
        val folders = CameraBackup.settings(context).folders.map(::File).groupBy { it.name }
        if (!source.online(context)) return@withContext Proof(0, 0, away = true)
        val engines = looked.holders.map { source.engine(context, it.account) }
        val limit = if (PhoneFacts.unmetered(context)) BIG else SMALL
        /** The phone's own file for what's in the cloud, if it hasn't changed since. */
        fun own(node: CloudNode): File? {
            val key = node.source?.takeIf { it.startsWith("dir:") } ?: return null
            val path = key.removePrefix("dir:").substringBeforeLast(':').substringBeforeLast(':')
            return folders[path.substringBefore('/')]?.firstNotNullOfOrNull { f -> File(f, path.substringAfter('/')).takeIf { it.isFile && CameraBackup.folderKey(f, it) == key } }
        }
        val all = engines.filterNotNull().flatMap { e -> e.index.all().filter { it.source?.startsWith("dir:") == true && !it.folder }.map { e to it } }.shuffled()
        val some = all.asSequence().filter { it.second.size in 1..limit }.mapNotNull { (e, n) -> own(n)?.let { Triple(e, n, it) } }.take(FILES).toList()
            .ifEmpty { all.sortedBy { it.second.size }.asSequence().mapNotNull { (e, n) -> own(n)?.let { Triple(e, n, it) } }.take(1).toList() }
        if (some.isEmpty()) return@withContext if (engines.any { it == null }) Proof(0, 0, away = true)
            else looked.read.values.filter { it.state == ReadBack.State.Read }.takeIf { it.isNotEmpty() }?.let { tell(it.size, it.size); Proof(it.size, it.size) }
        var same = 0
        val broken = ArrayList<String>()
        var away = false
        some.forEachIndexed { i, (engine, node, file) ->
            tell(i + 1, some.size)
            try {
                // The download checks the cloud's file against the hash it was sent with; the phone's own has to have the same.
                if (withTimeoutOrNull(PATIENCE_MS) { engine.download(node, Nowhere); true } == null) away = true
                else if (node.sha256.isEmpty() || sha(file) == node.sha256) same++ else broken += node.name
            } catch (e: CancellationException) { throw e } catch (e: Exception) { if (damaged(e)) broken += node.name else away = true }
        }
        Proof(some.size, same, broken, away)
    }

    private object Nowhere : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    private fun sha(file: File): String = CloudCrypto.sha256().also { d -> file.inputStream().use { input -> val b = ByteArray(1 shl 16); while (true) { val n = input.read(b); if (n < 0) break; d.update(b, 0, n) } } }.digest().joinToString("") { "%02x".format(it) }

    // ---- The apps that matter here -----------------------------------------------------------------------------------------------

    internal val WHATSAPP = listOf("com.whatsapp", "com.whatsapp.w4b")
    private const val GOOGLE = "com.google.android.gms"
    internal const val GOOGLE_CODES = "com.google.android.apps.authenticator2"
    internal const val SIGNAL = "org.thoughtcrime.securesms"
    /** Authenticators by their package names. */
    internal val CODES = listOf(GOOGLE_CODES, "com.azure.authenticator", "com.authy.authy", "com.duosecurity.duomobile", "com.beemdevelopment.aegis", "com.twofasapp", "io.ente.auth",
        "proton.android.authenticator", "org.fedorahosted.freeotp", "org.liberty.android.freeotpplus", "com.okta.android.auth", "com.lastpass.authenticator", "com.yubico.yubioath")

    internal fun hasWhatsApp(context: Context): Boolean = WHATSAPP.any { installed(context, it) }
    private fun installed(context: Context, pkg: String): Boolean = runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    internal fun codes(context: Context): List<Locked> = CODES.mapNotNull { pkg ->
        try { Locked(pkg, context.packageManager.getApplicationInfo(pkg, 0).loadLabel(context.packageManager).toString()) } catch (_: PackageManager.NameNotFoundException) { null }
    }

    /** The apps whose logins and chats stay behind: everything that isn't the phone's own, without Qefto. */
    internal suspend fun staying(context: Context) = runCatching { AppsCopy.here(context).map { it.first } }.getOrDefault(emptyList())

    internal fun setForTest(looked: Looked?, going: Going? = null) { found.value = looked; this.going.value = going }
}

private object PhoneSource : CheckSource {
    override fun holders(context: Context): List<Holder> {
        val ids = CloudAccounts.all(context)
        val book = SwitchBook.get(context)
        val folders = CameraBackup.settings(context).let { s -> s.folders.mapNotNull { s.accountOf(it, ids) } }
        val sets = ids.filter { id -> Cloud.of(context, id).knownIndex()?.let { PhoneSets.of(it, book.id) } != null }
        return (listOf(SwitchBook.account(context, book)) + folders + sets).distinct().map { id -> Cloud.of(context, id).let { Holder(id, it.named, it.lockMark()) } }
    }

    override suspend fun engine(context: Context, account: String): CloudEngine? = Cloud.of(context, account).let { c ->
        c.engine ?: run { c.resume(); if (c.awaitReady(30_000)) c.engine else null }
    }

    override fun online(context: Context): Boolean = PhoneFacts.online(context)

    override suspend fun wayBack(context: Context, account: String): WayBack? { engine(context, account) ?: return null; return Cloud.of(context, account).wayBack() }

    override suspend fun look(context: Context, tell: (Piece, Int, Int, Int) -> Unit): Known = PhoneFacts.look(context, tell = tell)
}
