package dev.nostafobic.qefto.phonecopy

import android.content.Context
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.cloud.BackupHolds
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudSource
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.cloud.resume
import dev.nostafobic.qefto.cloud.uploadSources
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.files.AppBackup
import dev.nostafobic.qefto.files.InstalledApp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException

/**
 * The install files of this phone's apps (docs/v3/05-apps.md › What's saved, and when): each once; one that's in no store again
 * at every update, one from a store at most once a month. Those in no store go before the photos, because nobody else has them;
 * the others after, because their store gives them back for nothing. The last two versions stay.
 */
internal object AppFiles {
    val MONTH_MS = TimeUnit.DAYS.toMillis(30)
    private const val VERSIONS = 2
    /** A bundle's parts are found by 32-bit numbers, so a larger one can't be written; only games are, and their store has them. */
    internal const val LARGEST = 0xFFFF_0000L

    private val going = kotlinx.coroutines.flow.MutableStateFlow<CameraBackup.Pass?>(null)
    /** The app's file going up now, null between them. */
    val now: kotlinx.coroutines.flow.StateFlow<CameraBackup.Pass?> = going

    /** Apps someone tapped Save for: they go first, and now. */
    private val asked: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** What's still to be sent, in its order. [saved]: this phone's files, in every account. */
    fun wanted(here: List<Pair<InstalledApp, AppEntry>>, saved: List<AppFile>, out: Set<String>, now: Long, first: Set<String> = emptySet()): List<Pair<InstalledApp, AppEntry>> {
        val files = saved.groupBy { it.pkg }
        return here.filter { (_, a) ->
            val mine = files[a.pkg].orEmpty()
            when {
                a.pkg in out || a.pkg in Stores.only || a.size !in 1..LARGEST || mine.any { it.code == a.code } -> false
                mine.isEmpty() || !a.returns || a.pkg in first -> true
                else -> now - mine.maxOf { it.at } >= MONTH_MS
            }
        }.sortedWith(compareBy({ it.second.pkg !in first }, { it.second.returns }, { it.second.size }))
    }

    /** Saves [pkgs] as soon as there's Wi-Fi; false where there's none now. */
    fun save(context: Context, pkgs: Collection<String>): Boolean {
        asked += pkgs
        // Asked for, so they aren't paused any more.
        BackupHolds.release(context, listOf(BackupHolds.APPS))
        SwitchBook.update(context) { it.copy(on = it.on + CopyKind.Apps, appsOut = it.appsOut - pkgs.toSet(), filesLeft = -1) }
        return PhoneCopy.now(context)
    }

    /** This phone's files, in every account that's known. */
    fun saved(context: Context, id: String = SwitchBook.get(context).id): List<AppFile> = if (id.isEmpty()) emptyList()
        else CloudAccounts.all(context).flatMap { account -> Cloud.of(context, account).knownIndex()?.let { PhoneSets.apps(it, id) }.orEmpty() }

    /**
     * Deletes the files an earlier version saved of apps that came with the phone: no list names them since (N-456), so nobody would
     * ever find or delete them (N-458). Only what the look at the phone just now ([AppsCopy.own]) says is on it, and nothing kept for good.
     */
    suspend fun dropOwn(context: Context) {
        val id = SwitchBook.get(context).id
        val own = AppsCopy.own
        if (id.isEmpty() || own.isEmpty()) return
        for (account in CloudAccounts.all(context)) {
            val cloud = Cloud.of(context, account)
            if (cloud.knownIndex()?.let { PhoneSets.apps(it, id) }.orEmpty().none { it.pkg in own && !it.kept }) continue
            val engine = cloud.engine ?: run { cloud.resume(); if (cloud.awaitReady(60_000)) cloud.engine else null } ?: continue
            val gone = PhoneSets.dropApps(engine, id, own)
            if (gone > 0) { QeftoLog.i("switch", "$gone saved files of the phone's own apps deleted"); cloud.changed() }
        }
    }

    /** What a pass brought: how many files arrived, how many didn't, how many are left for the next. */
    data class Brought(val saved: Int = 0, val failed: Int = 0, val left: Int = 0)

    /** What the shared check found to send, once for both its turns. [batch]: their card. */
    class Look(val here: List<Pair<InstalledApp, AppEntry>>, val wanted: List<Pair<InstalledApp, AppEntry>>, val first: Set<String>, val account: String, val batch: String)

    /** Looks what's to be sent; null where there's nothing. That costs nothing: it looks only after a new list, after a pass that was cut short, or when someone asked. */
    suspend fun look(context: Context): Look? {
        val book = SwitchBook.get(context)
        if (!PhoneCopy.active(context) || CopyKind.Apps !in book.on || book.kinds[CopyKind.Apps] == null || book.filesLeft == 0 && asked.isEmpty() || BackupHolds.isHeld(context, BackupHolds.APPS)) return null
        val cloud = Cloud.of(context, SwitchBook.account(context, book))
        if (cloud.engine == null) return null
        val now = System.currentTimeMillis()
        val first = asked.toSet()
        return try {
            val here = AppsCopy.here(context)
            Look(here, wanted(here, saved(context, book.id), book.appsOut, now, first), first, cloud.accountId, BackupHolds.batchOf(context, BackupHolds.APPS) ?: "apps-$now")
        } catch (e: CancellationException) { throw e } catch (e: Exception) { QeftoLog.w("switch", "The apps couldn't be looked at: ${e.javaClass.simpleName}"); null }
    }

    /** What was asked for goes now, whoever has it. */
    private fun turn(stores: Boolean, a: AppEntry, first: Set<String>) = if (stores) a.returns && a.pkg !in first else !a.returns || a.pkg in first

    /** One turn's files, as the backup's list shows them before they go. */
    fun queued(look: Look, stores: Boolean): List<CameraBackup.Queued> = look.wanted.filter { turn(stores, it.second, look.first) }
        .map { (app, a) -> CameraBackup.Queued(a.queueKey, app.label, a.size, look.account, look.batch, tr("Apps")) }

    /** This part of the shared check. [stores]: whether it's the turn of the apps a store has. */
    suspend fun pass(context: Context, look: Look, stores: Boolean, stopped: () -> Boolean, progress: (CameraBackup.Pass) -> Unit = {}): Brought {
        val cloud = Cloud.of(context, look.account)
        val engine = cloud.engine ?: return Brought()
        return try {
            send(context, engine, { saved(context) }, stores, stopped, progress = progress, here = look.here,
                over = { a -> CameraBackup.passesOver(context, a.queueKey, BackupHolds.APPS) }) { source, parent, a ->
                // Its own copy, also where the same file is somewhere else in the cloud: this one has to be found by the phone's name.
                var later = false
                val sent = cloud.uploadSources(listOf(source), parent, stopped = { later = true }, batch = look.batch, title = tr("Apps"), twins = false, listed = { CameraBackup.taken(a.queueKey) })
                if (later) throw Later()
                if (sent != 1) throw IOException()
            }.also { if (it.saved > 0) cloud.changed() }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { QeftoLog.w("switch", "The apps' files stopped: ${e.javaClass.simpleName}"); Brought(failed = 1) }
    }

    /** It was paused, or left out of this check: it didn't fail, and waits for the next. */
    internal class Later : Exception()

    internal suspend fun send(context: Context, engine: CloudEngine, saved: () -> List<AppFile>, stores: Boolean, stopped: () -> Boolean = { false }, now: Long = System.currentTimeMillis(),
        progress: (CameraBackup.Pass) -> Unit = {}, here: List<Pair<InstalledApp, AppEntry>>? = null,
        over: (AppEntry) -> Boolean = { false }, upload: suspend (CloudSource, String, AppEntry) -> Unit): Brought {
        val book = SwitchBook.get(context)
        val first = asked.toSet()
        val all = wanted(here ?: AppsCopy.here(context), saved(), book.appsOut, now, first)
        val (mine, later) = all.partition { (_, a) -> turn(stores, a, first) }
        var done = 0; var failed = 0
        if (mine.isNotEmpty()) {
            // After a move to another account this one may not know the phone yet.
            val parent = PhoneSets.appsFolder(engine, PhoneSets.of(engine.index, book.id) ?: PhoneSets.open(engine, PhoneCopy.card(book)))
            val pass = CameraBackup.PassCounter(mine.size, mine.sumOf { it.second.size }) { going.value = it; progress(it) }
            try { for ((app, a) in mine) {
                if (stopped()) break
                // Left out, or turned off, since the pass began.
                if (SwitchBook.get(context).let { CopyKind.Apps !in it.on || a.pkg in it.appsOut }) { CameraBackup.taken(a.queueKey); pass.done(a.size); continue }
                if (over(a)) { pass.done(a.size); continue }
                pass.start(app.label, a.size)
                try {
                    upload(source(book.id, app, a, since(context, a, now)), parent, a)
                    asked -= a.pkg
                    begun(context).edit().remove(a.key).apply()
                    runCatching { PhoneSets.tidyApp(engine, book.id, a.pkg, VERSIONS) }
                    done++
                } catch (e: CancellationException) { throw e }
                catch (_: Later) { }
                catch (e: Exception) { failed++; asked -= a.pkg; QeftoLog.w("switch", "An app's file couldn't be saved (${a.size} bytes): ${e.javaClass.simpleName}") }
                pass.done(a.size)
            } } finally { going.value = null }
        }
        // One that fails waits for the next list, or a phone that can't be read would be asked every hour.
        val left = (mine.size - done - failed).coerceAtLeast(0) + if (stores) 0 else later.size
        if (stores || later.isEmpty() || left > 0) SwitchBook.update(context) { it.copy(filesLeft = left, filesFailed = failed + if (stores) later.size else 0) }
        if (left == 0) PhoneCopy.replaced(context, engine)
        if (done + failed > 0) QeftoLog.i("switch", "Apps' files: $done saved, $failed failed, $left left")
        return Brought(done, failed, left)
    }

    private fun begun(context: Context) = context.getSharedPreferences("qefto.switch.files", Context.MODE_PRIVATE)
    private val AppEntry.key get() = "$pkg/$code"
    /** How the backup's list knows it before it goes. */
    private val AppEntry.queueKey get() = "app:$key"
    /** When [a] was first tried: part of the name its upload is known by, so one that was cut off goes on from its last part. */
    private fun since(context: Context, a: AppEntry, now: Long): Long = begun(context).let { p -> p.getLong(a.key, 0L).takeIf { it in (now - MONTH_MS)..now } ?: now.also { p.edit().putLong(a.key, it).apply() } }

    /** [app] as an upload: its own file, or all its parts in one, read as they go, so no room is needed for a copy. */
    internal fun source(id: String, app: InstalledApp, a: AppEntry, at: Long): CloudSource {
        val files = files(app)
        val name = AppBackup.fileName(app)
        val mark = PhoneSets.appSource(id, a, at)
        if (files.size == 1) return CloudSource(name, files[0].second.length(), "application/vnd.android.package-archive", at, { files[0].second.inputStream() }, source = mark)
        val parts = Parts(files)
        return CloudSource(name, parts.size, "application/octet-stream", at, { parts.open() }, source = mark)
    }

    internal fun files(app: InstalledApp): List<Pair<String, File>> = listOf("base.apk" to File(app.info.sourceDir)) + app.info.splitSourceDirs.orEmpty().map(::File).map { it.name to it }.sortedBy { it.first }

    /**
     * Files joined as an .apks: a zip that isn't squeezed (an app's parts are already), so its size is known before it's made and
     * it's the same bytes each time. An upload that was cut off can only go on with those.
     */
    internal class Parts(private val files: List<Pair<String, File>>) {
        private class One(val name: ByteArray, val file: File, val size: Long, val at: Long) {
            val sum: Long by lazy { CRC32().also { crc -> file.inputStream().use { input -> val b = ByteArray(1 shl 16); while (true) { val n = input.read(b); if (n < 0) break; crc.update(b, 0, n) } } }.value }
        }
        private val all: List<One>
        private val tail: Long
        val size: Long

        init {
            var at = 0L
            all = files.map { (name, file) -> One(name.toByteArray(), file, file.length(), at).also { at += 30 + it.name.size + it.size } }
            tail = at
            size = at + all.sumOf { 46L + it.name.size } + 22
            require(size <= 0xFFFF_FFFFL) { "too large" }
        }

        private class Bytes {
            val out = ByteArrayOutputStream()
            fun two(v: Int) = apply { out.write(v); out.write(v shr 8) }
            fun four(v: Long) = apply { two((v and 0xFFFF).toInt()); two((v shr 16 and 0xFFFF).toInt()) }
            /** What a part's two headers have in common. The day is always 1 January 1980, where a zip's calendar begins. */
            fun facts(one: One) = two(20).two(0x0800).two(0).two(0).two(0x0021).four(one.sum).four(one.size).four(one.size).two(one.name.size).two(0)
            fun stream(): InputStream = ByteArrayInputStream(out.toByteArray())
        }

        fun open(): InputStream = Joined(all.flatMap { one ->
            listOf({ Bytes().four(0x04034b50L).facts(one).apply { out.write(one.name) }.stream() }, { one.file.inputStream() })
        } + {
            val end = Bytes()
            all.forEach { one -> end.four(0x02014b50L).two(20).facts(one).two(0).two(0).two(0).four(0).four(one.at); end.out.write(one.name) }
            val middle = end.out.size().toLong()
            end.four(0x06054b50L).two(0).two(0).two(all.size).two(all.size).four(middle).four(tail).two(0).stream()
        })
    }

    /** One after another; each is opened when its turn comes, and none after a stop (Java's own opens all that's left to close it). */
    private class Joined(pieces: List<() -> InputStream>) : InputStream() {
        private val left = pieces.iterator()
        private var now: InputStream? = null
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (true) {
                val from = now ?: if (left.hasNext()) left.next()().also { now = it } else return -1
                val n = from.read(b, off, len)
                if (n >= 0) return n
                from.close(); now = null
            }
        }
        override fun close() { now?.close(); now = null; while (left.hasNext()) left.next() }
    }

    internal fun forgetAsked() = asked.clear()
}
