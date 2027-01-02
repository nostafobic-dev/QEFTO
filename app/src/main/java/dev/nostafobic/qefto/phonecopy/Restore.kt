package dev.nostafobic.qefto.phonecopy

import android.Manifest
import android.content.Context
import android.media.MediaScannerConnection
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.CloudDamagedException
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.files.PhoneFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** What became of one kind: [back] came, [there] were on the phone already, [left] were left to the Google account, [failed] didn't come, and [why]. */
@Immutable
data class Tally(val of: Int = 0, val back: Int = 0, val there: Int = 0, val left: Int = 0, val failed: Int = 0, val why: String = "")

/** A phone on its way back, as it's remembered: a stop, a restart or a closed app goes on from here. Of the copy's content only the packages of its apps are in it. */
@Immutable
data class RestoreState(
    val id: String = "", val label: String = "",
    /** The person said it's the same phone as before; false: another one. */
    val same: Boolean = false,
    val began: Long = 0L,
    /** When it last got on. */
    val touched: Long = 0L,
    val pick: Set<Piece> = emptySet(),
    /** Folders left out, by where they were. */
    val skip: Set<String> = emptySet(),
    val done: Map<Piece, Tally> = emptyMap(),
    /** Apps that were gone through, and why one didn't come ("" where it did, or a store was asked). */
    val apps: Map<String, String> = emptyMap(),
    /** What the copy had, and what was in another account. */
    val counts: Map<Piece, Int> = emptyMap(), val where: Map<Piece, String> = emptyMap(),
    val finished: Long = 0L,
    /** Phones whose offer was answered with "Not now". */
    val later: Set<String> = emptySet(),
    /** The emergency file it comes from ([EmergencyOpen.ticket]); empty where it comes from the cloud. */
    val file: String = "",
) {
    /** A phone is being brought back and isn't all here yet. */
    val going: Boolean get() = id.isNotEmpty() && finished == 0L
}

internal object RestoreBook {
    private const val PREFS = "qefto.switch.restore"
    private val now = MutableStateFlow<RestoreState?>(null)
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun state(context: Context): StateFlow<RestoreState> { get(context); @Suppress("UNCHECKED_CAST") return now.asStateFlow() as StateFlow<RestoreState> }
    @Synchronized fun get(context: Context): RestoreState = now.value ?: read(prefs(context).getString("state", null)).also { now.value = it }
    @Synchronized fun update(context: Context, change: (RestoreState) -> RestoreState): RestoreState {
        val next = change(get(context))
        if (next != now.value) { prefs(context).edit().putString("state", json(next).toString()).apply(); now.value = next }
        return next
    }
    internal fun resetForTest(context: Context) { prefs(context).edit().clear().commit(); now.value = null }
    /** As after a new start of the app: only what's written down is known. */
    internal fun forgetForTest() { now.value = null }

    internal fun json(s: RestoreState): JSONObject = JSONObject().put("v", 1).put("id", s.id).put("label", s.label).put("same", s.same).put("began", s.began).put("touched", s.touched).put("finished", s.finished)
        .put("pick", JSONArray(s.pick.map { it.key }.sorted())).put("skip", JSONArray(s.skip.sorted())).put("later", JSONArray(s.later.sorted()))
        .put("file", s.file).put("apps", JSONObject().also { o -> s.apps.forEach { (k, v) -> o.put(k, v) } }).put("counts", JSONObject().also { o -> s.counts.forEach { (k, v) -> o.put(k.key, v) } })
        .put("where", JSONObject().also { o -> s.where.forEach { (k, v) -> o.put(k.key, v) } })
        .put("done", JSONObject().also { o -> s.done.forEach { (k, t) -> o.put(k.key, JSONArray(listOf(t.of, t.back, t.there, t.left, t.failed, t.why))) } })

    internal fun read(text: String?): RestoreState = runCatching {
        val o = JSONObject(text ?: return RestoreState())
        fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) } }.orEmpty()
        fun <T> map(key: String, read: (JSONObject, String) -> T) = o.optJSONObject(key)?.let { m -> m.keys().asSequence().associateWith { read(m, it) } }.orEmpty()
        fun piece(key: String) = Piece.entries.first { it.key == key }
        RestoreState(o.optString("id"), o.optString("label"), o.optBoolean("same"), o.optLong("began"), o.optLong("touched"), list("pick").mapTo(LinkedHashSet()) { piece(it) }, list("skip"),
            map("done") { m, k -> m.getJSONArray(k).let { Tally(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4), it.getString(5)) } }.mapKeys { piece(it.key) },
            map("apps") { m, k -> m.getString(k) }, map("counts") { m, k -> m.getInt(k) }.mapKeys { piece(it.key) }, map("where") { m, k -> m.getString(k) }.mapKeys { piece(it.key) },
            o.optLong("finished"), list("later"), o.optString("file"))
    }.getOrDefault(RestoreState())
}

/**
 * Brings a phone back (docs/v3/06-restore.md), one kind after another: what shows at once first. Nothing on the phone is written
 * over and nothing doubles, so every step can be stopped anywhere and simply be done again. The copy in the cloud stays whole.
 */
internal object Restore {
    val ORDER = listOf(Piece.Photos, Piece.Contacts, Piece.Calls, Piece.Apps, Piece.Messages, Piece.Folders)
    /** From an emergency file the photos really come down, which takes its time: what's small and wanted first goes before them. */
    private val FILE_ORDER = listOf(Piece.Contacts, Piece.Calls, Piece.Apps, Piece.Messages, Piece.Photos, Piece.Folders)
    fun order(s: RestoreState): List<Piece> = if (s.file.isEmpty()) ORDER else FILE_ORDER
    /** What can take hours, and goes on without the app. */
    private fun long(s: RestoreState, piece: Piece) = piece == Piece.Folders || piece == Piece.Photos && s.file.isNotEmpty()
    internal fun next(s: RestoreState): Piece? = order(s).firstOrNull { it in s.pick && it !in s.done }
    /** As long as a line takes to be read; a step that takes longer doesn't wait at all. */
    const val LEAST_MS = 1_100L
    /** What's being brought back holds new copies up, but a phone nobody came back to must not stay without one. */
    private val HOLD_MS = TimeUnit.HOURS.toMillis(24)
    private const val ROOM = 200L shl 20

    internal val NO = msg("Android didn't allow it")
    internal val AWAY = msg("The cloud can't be reached")
    internal val DAMAGED = msg("Its copy is damaged")
    internal val FULL = msg("There's no room left on this phone")
    internal val FILES = msg("Qefto may not write files yet")
    private val WRITE = msg("It couldn't be written on this phone")

    /** Where it is: [done] of [of] of [piece]; [paused] with [why] where it didn't stop by itself. */
    @Immutable
    data class Going(val piece: Piece? = null, val done: Int = 0, val of: Int = 0, val bytes: Long = 0L, val paused: Boolean = false, val why: String = "")

    private val state = MutableStateFlow<Going?>(null)
    /** Null while nothing runs. */
    val current: StateFlow<Going?> = state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var job: Job? = null
    private val one = Mutex()
    internal var places: suspend (Context) -> List<Place> = OldPhones::awake
    /** Where the phone on its way comes from: its emergency file, which needs no internet, or the accounts. */
    internal suspend fun from(context: Context, s: RestoreState = RestoreBook.get(context)): List<Place> = if (s.file.isEmpty()) places(context) else listOf(EmergencyOpen.place(context, s.file).place)
    internal var online: (Context) -> Boolean = PhoneFacts::online
    /** What follows once all of it is here; a stand-in in tests. */
    internal var after: (Context) -> Unit = { c -> CameraBackup.schedule(c); PhoneCopy.now(c) }
    internal var root: () -> File = { PhoneFiles.root }
    internal var room: (File) -> Long = { it.usableSpace }
    internal var files: () -> Boolean = { PhoneFiles.granted }
    /** The last one's apps, as their list says. */
    private val letters = MutableStateFlow<List<String>>(emptyList())
    /** First letters of the contacts on their way, for the page. */
    val faces: StateFlow<List<String>> = letters.asStateFlow()
    private val listed = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = listed.asStateFlow()

    /** Nothing new is copied up while a phone comes back: a half-filled one isn't worth keeping. */
    fun holds(context: Context, now: Long = System.currentTimeMillis()): Boolean = RestoreBook.get(context).let { it.going && now - it.touched < HOLD_MS }

    /** What can come from [phone]: what's here, and isn't messages (Android lets Qefto write none). */
    fun can(phone: OldPhone): Set<Piece> = ORDER.filterTo(LinkedHashSet()) { phone.has(it) && it != Piece.Messages }

    /**
     * Begins with [phone]. [same]: whether this is that phone, or null where this one has a copy of its own already. The same
     * phone goes on with its old set; another one starts its own, and the old set stays as it is.
     */
    suspend fun begin(context: Context, phone: OldPhone, same: Boolean?, pick: Set<Piece>, skip: Set<String> = emptySet(), now: Long = System.currentTimeMillis(), /** As [RestoreState.file]. */ file: String = "") {
        if (same == true) adopt(context, phone, now)
        else if (same == false) SwitchBook.setUp(context, PhoneCopy.sources.map { it.kind }.filter { it.piece in phone.pieces }.toSet().ifEmpty { SwitchState().on })
        listed.value = emptyList()
        RestoreBook.update(context) { RestoreState(phone.id, phone.label, same == true, now, now, pick.intersect(can(phone)), skip, counts = phone.pieces.mapValues { it.value.count }.filterValues { it > 0 },
            where = phone.pieces.mapValues { it.value.where }.filterValues { it.isNotEmpty() }, later = if (file.isEmpty()) it.later else it.later + phone.id, file = file) }
    }

    private suspend fun adopt(context: Context, phone: OldPhone, now: Long) {
        val all = places(context)
        val kinds = LinkedHashMap<CopyKind, KindState>()
        var account = ""; var newest = 0L; var created = now
        for (p in all) PhoneSets.of(p.index, phone.id)?.let { set ->
            set.newest.forEach { (kind, copy) -> if ((kinds[kind]?.at ?: 0L) < copy.at) kinds[kind] = KindState(copy.at, copy.count) }
            if (set.last > newest) { newest = set.last; account = p.account }
            created = minOf(created, runCatching { p.engine?.let { PhoneSets.card(it, set)?.created } }.getOrNull() ?: now)
        }
        SwitchBook.adopt(context, phone.id, phone.label, created, kinds, account, now)
    }

    /** Goes on with what's left, in the app's own time; the folders are handed to [RestoreWork], which goes on without the app. */
    fun start(context: Context) {
        val app = context.applicationContext
        state.update { it?.copy(paused = false, why = "") }
        if (job?.isActive == true) return
        job = scope.launch {
            try { if (!run(app, folders = false)) { state.value = Going(next(RestoreBook.get(app)) ?: Piece.Folders); RestoreWork.begin(app) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { QeftoLog.w("switch", "Bringing back stopped: ${e.javaClass.simpleName}"); state.value = null }
        }
    }

    internal fun setPaused(on: Boolean) = state.update { it?.copy(paused = on, why = if (on) it.why else "") }

    fun pause() { state.update { it?.copy(paused = true) }; AppsBack.pause() }
    fun goOn(context: Context) { AppsBack.goOn(); start(context) }

    /** The apps that are left can come later: what follows them doesn't wait. */
    fun leaveApps() { leaving = true; AppsBack.stop() }
    @Volatile private var leaving = false

    /** Ends it where it is: what didn't come is named on the last page and can be brought later. */
    fun end(context: Context) { job?.cancel(); AppsBack.stop(); RestoreWork.stop(context); state.value = null; finish(context) }

    private fun finish(context: Context, now: Long = System.currentTimeMillis()) {
        RestoreBook.update(context) { it.copy(finished = now, touched = now) }
        after(context)
    }

    /** What's left of it, one kind after another. False: the folders are still to come and [folders] said not to take them here. */
    internal suspend fun run(context: Context, folders: Boolean = true, least: Long = LEAST_MS): Boolean = one.withLock {
        try {
            while (true) {
                val s = RestoreBook.get(context)
                if (!s.going) return true
                val piece = next(s) ?: break
                if (long(s, piece) && !folders) return false
                val began = System.nanoTime()
                state.value = Going(piece, 0, s.counts[piece] ?: 0)
                val tally = try { step(context, s, piece) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    when {
                        e is SecurityException -> Tally(s.counts[piece] ?: 0, failed = s.counts[piece] ?: 0, why = NO)
                        CheckRun.damaged(e) -> Tally(s.counts[piece] ?: 0, failed = s.counts[piece] ?: 0, why = DAMAGED)
                        else -> { QeftoLog.w("switch", "Bringing back ${piece.key} waits: ${e.javaClass.simpleName}"); hold(if (e is NoRoom) FULL else if (e is EmergencyException) Emergency.GONE else if (s.file.isNotEmpty()) WRITE else AWAY); null }
                    }
                } ?: continue
                val spent = (System.nanoTime() - began) / 1_000_000
                if (spent < least) delay(least - spent)
                unpaused()
                RestoreBook.update(context) { it.copy(done = it.done + (piece to tally), touched = System.currentTimeMillis()) }
                QeftoLog.i("switch", "${piece.key}: ${tally.back} back, ${tally.there} there, ${tally.left} left to Google, ${tally.failed} failed")
            }
            finish(context)
            true
        } finally { state.value = null }
    }

    private class NoRoom : Exception()

    private suspend fun hold(why: String) { state.update { it?.copy(paused = true, why = why) }; unpaused() }
    private suspend fun unpaused() { state.first { it == null || !it.paused } }
    private fun paused() = state.value?.paused == true
    private fun tell(done: Int, of: Int) = state.update { it?.copy(done = done, of = of) }

    /** One kind. Null: it was held on the way, and is done again from where it is. */
    private suspend fun step(context: Context, s: RestoreState, piece: Piece): Tally? {
        when (piece) {
            // They're in the cloud, show at once, and come down when one is opened.
            Piece.Photos -> { if (s.file.isNotEmpty()) return files(context, s, piece); val n = s.counts[piece] ?: 0; tell(n, n); return Tally(n, n) }
            Piece.Messages -> return Tally()
            Piece.Contacts -> {
                val people = newest(context, s.id, CopyKind.Contacts) { ContactsFile.read(it) }.firstOrNull() ?: return Tally(s.counts[piece] ?: 0, failed = s.counts[piece] ?: 0, why = DAMAGED)
                letters.value = people.mapNotNull { p -> p.name.trim().takeIf { it.isNotEmpty() }?.let { n -> n.substring(0, n.offsetByCodePoints(0, 1)).uppercase() }?.takeIf { it[0].isLetter() } }.distinct().take(40)
                val back = ContactsCopy.bringBack(context, people, stopped = ::paused) { tell(it, people.size) }
                if (paused()) { unpaused(); return null }
                return Tally(people.size, back.back, back.there, back.google)
            }
            Piece.Calls -> {
                // After a move to another account the history is in both.
                val all = newest(context, s.id, CopyKind.Calls) { CallsFile.read(it) }.ifEmpty { return Tally(s.counts[piece] ?: 0, failed = s.counts[piece] ?: 0, why = DAMAGED) }.flatten().distinctBy { it.key }.sortedBy { it.at }
                val back = CallsCopy.bringBack(context, all, stopped = ::paused) { tell(it, all.size) }
                if (paused()) { unpaused(); return null }
                return Tally(all.size, back.back, back.there)
            }
            Piece.Apps -> return apps(context, s)
            Piece.Folders -> return files(context, s, piece)
        }
    }

    /** The newest copy of [kind] that can be read, of each account, the newest account's first. A damaged one is passed over. */
    private suspend fun <T> newest(context: Context, id: String, kind: CopyKind, read: (ByteArray) -> T): List<T> {
        val all = from(context)
        // An account that holds it and can't be reached: this waits, or a part would be missing without a word.
        if (all.any { p -> !p.awake && PhoneSets.copies(p.index, id, kind).isNotEmpty() }) throw java.io.IOException()
        return all.mapNotNull { p ->
            var got: Pair<Long, T>? = null
            for (copy in PhoneSets.copies(p.index, id, kind)) {
                got = try { copy.at to read(p.bytes(copy.node)) } catch (e: CancellationException) { throw e } catch (e: Exception) { if (!CheckRun.damaged(e)) throw e; null }
                if (got != null) break
            }
            got
        }.sortedByDescending { it.first }.map { it.second }
    }

    /** The old phone's list, as it's shown and gone through. One that can't be read is said, never taken for a phone without apps. */
    suspend fun list(context: Context, id: String): List<AppEntry> = listed.value.ifEmpty { (newest(context, id, CopyKind.Apps) { AppsFile.read(it) }.firstOrNull() ?: throw CloudDamagedException(DAMAGED)).also { listed.value = it } }

    /** The apps a new phone asks for: not those that were gone, left out, or only came with the old phone. */
    fun wanted(context: Context, all: List<AppEntry>): List<AppEntry> = all.filter { it.gone == 0L && !it.out && it.pkg != context.packageName && (!it.own || Stores.name(it.from) != null && AppsBack.door.store(context, it.from)) }

    private suspend fun apps(context: Context, s: RestoreState): Tally {
        val all = list(context, s.id)
        // The same phone goes on leaving out what it left out before.
        if (s.same) all.filter { it.out }.map { it.pkg }.let { out -> if (out.isNotEmpty()) SwitchBook.update(context) { it.copy(appsOut = it.appsOut + out) } }
        val want = wanted(context, all)
        val saved = from(context, s).flatMap { PhoneSets.apps(it.index, s.id) }.groupBy { it.pkg }
        val own = s.file.isNotEmpty() && !online(context)
        val left = want.filter { it.pkg !in s.apps }
        leaving = false
        if (left.isNotEmpty()) {
            tell(want.size - left.size, want.size)
            if (!RestoreWork.shown) AppsBack.behind()
            AppsBack.start(context, left.map { AppsBack.One(it, AppsBack.way(context, it, saved[it.pkg].orEmpty(), own)) }, tapped = false) { one ->
                RestoreBook.update(context) { it.copy(apps = it.apps + (one.entry.pkg to if (one.at == AppsBack.At.Failed) one.why else ""), touched = System.currentTimeMillis()) }
                val gone = RestoreBook.get(context).apps
                tell(want.count { it.pkg in gone }, want.size)
            }
            if (paused()) AppsBack.pause()
            AppsBack.current.first { it == null || it.finished }
            if (!leaving) AppsBack.stop()
        }
        val here = want.count { AppsBack.door.installed(context, it.pkg) }
        return Tally(want.size, back = here, failed = want.size - here)
    }

    /** The files of the folders, or an emergency file's photos. */
    private suspend fun files(context: Context, s: RestoreState, piece: Piece): Tally? = withContext(Dispatchers.IO) {
        val all = from(context, s)
        val files = if (piece == Piece.Photos) all.flatMap { p -> p.file?.files.orEmpty().filter { it.photo } } else OldPhones.down(all, s.id, s.skip)
        if (files.isEmpty()) return@withContext Tally(s.counts[piece] ?: 0, back = s.counts[piece] ?: 0)
        if (!files()) { hold(FILES); return@withContext null }
        if (files.any { !it.place.awake }) throw java.io.IOException()
        val top = root()
        var back = 0; var there = 0; var failed = 0
        val new = ArrayList<String>()
        var left = files.sumOf { it.node.size }
        try {
            files.forEachIndexed { i, file ->
                coroutineContext.ensureActive()
                if (paused()) unpaused()
                state.update { it?.copy(done = i, of = files.size, bytes = left) }
                left -= file.node.size
                val to = file.target(top)
                when {
                    to == null -> failed++
                    // What's there stays, also in another version: nothing is written over.
                    to.exists() -> there++
                    else -> {
                        if (room(top) < file.node.size + ROOM) throw NoRoom()
                        try { fetch(file, to); new += to.path; back++ }
                        catch (e: CancellationException) { throw e } catch (e: Exception) { if (!CheckRun.damaged(e) && e !is java.io.FileNotFoundException) throw e; failed++ }
                    }
                }
                if (i % 20 == 0) RestoreBook.update(context) { it.copy(touched = System.currentTimeMillis()) }
            }
            tell(files.size, files.size)
        } finally { if (new.isNotEmpty()) runCatching { MediaScannerConnection.scanFile(context, new.toTypedArray(), null, null) } }
        Tally(files.size, back, there, failed = failed)
    }

    /** Beside its place first, and moved there whole, so a stop never leaves half a file under a file's name. Its date is the old one: the folder's backup knows it again. */
    private suspend fun fetch(file: OldPhones.OldFile, to: File) {
        to.parentFile?.mkdirs()
        val half = File(to.parentFile, ".${to.name}.qefto")
        try {
            half.outputStream().use { file.place.read(file.node, it) }
            half.setLastModified(file.modified)
            if (to.exists() || !half.renameTo(to)) throw java.io.FileNotFoundException(to.name)
        } finally { half.delete() }
    }

    /** Brings the contacts that were left to the Google account after all; how many came. */
    suspend fun google(context: Context, id: String): Int {
        val people = newest(context, id, CopyKind.Contacts) { ContactsFile.read(it) }.firstOrNull() ?: throw java.io.IOException()
        return ContactsCopy.bringBack(context, people, withGoogle = true).back.also { RestoreBook.update(context) { s -> s.copy(done = s.done[Piece.Contacts]?.let { t -> s.done + (Piece.Contacts to t.copy(back = t.back + it, left = 0)) } ?: s.done) } }
    }

    /** Turns on the backup of the folders phone [id] had backed up, as far as they're on this phone; returns their names. */
    suspend fun sameFolders(context: Context, id: String): List<String> {
        val from = from(context)
        val some = (from.firstNotNullOfOrNull { it.file }?.reader?.list?.card?.folders ?: OldPhones.one(from, id).folders.map { it.path }).map { File(root(), it) }.filter { it.isDirectory }
        if (some.isEmpty()) return emptyList()
        CameraBackup.save(context, some.fold(CameraBackup.settings(context)) { s, f -> s.withFolder(f.path, dev.nostafobic.qefto.cloud.CloudAccounts.shownId(context)) })
        CameraBackup.runNow(context)
        return some.map { it.name }
    }

    /** What Android has to allow for [pick], that it doesn't yet. */
    fun needs(context: Context, pick: Set<Piece>): List<String> = buildList {
        if (Piece.Contacts in pick) { add(Manifest.permission.READ_CONTACTS); add(Manifest.permission.WRITE_CONTACTS) }
        if (Piece.Calls in pick) { add(Manifest.permission.READ_CALL_LOG); add(Manifest.permission.WRITE_CALL_LOG) }
    }.filterNot { granted(context, it) }

    internal fun setForTest(going: Going?, apps: List<AppEntry> = emptyList(), faces: List<String> = emptyList()) { job?.cancel(); state.value = going; listed.value = apps; letters.value = faces }
}
