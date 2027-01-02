package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.os.Build
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.cloud.named
import dev.nostafobic.qefto.cloud.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/** One kind's content, packed. [count]: how many things, as the phone counts them; [news]: how many are new since last time, for the night's line. */
class Taken(val count: Int, val bytes: ByteArray, val news: Int = 0, /** Nothing in it: everything is in another account already. */ val empty: Boolean = false)

/** Where one kind is read from on this phone. */
interface CopySource {
    val kind: CopyKind
    /** Whether Android lets Qefto read it now. */
    fun allowed(context: Context): Boolean
    /** How many are on the phone now, or null when that can't be known. Cheap: the pages ask for it. */
    suspend fun count(context: Context): Int?
    /** Reads it. [before]: the last copy's bytes, for one that keeps a history; null where there's none. */
    suspend fun take(context: Context, before: suspend () -> ByteArray?): Taken
    /** How many copies stay; 1 for a history that holds everything itself. */
    val keep: Int get() = 30
}

/**
 * Switch's own copies (docs/v3/02-switch-home.md › The automatic backup): small, and first in every check, before the
 * folders' files. Each kind is read, compared with its last copy, and sent only if it changed. A kind counts as safe from
 * the moment its copy has arrived, not before.
 */
object PhoneCopy {
    internal var sources: List<CopySource> = listOf(ContactsCopy, CallsCopy, AppsCopy)

    data class Going(val kind: CopyKind, val index: Int, val count: Int)
    private val going = MutableStateFlow<Going?>(null)
    /** The kind being copied now, null between checks. */
    val current: StateFlow<Going?> = going.asStateFlow()

    /** What a check brought: the kinds that changed, with how many new things each. */
    data class Brought(val news: Map<CopyKind, Int> = emptyMap(), val failed: Set<CopyKind> = emptySet(), val waiting: String? = null,
        /** How many kinds it looked at, and whether it was stopped before the last. */
        val tried: Int = 0, val cut: Boolean = false)

    /** Whether there's anything for a check to do on this phone. */
    fun active(context: Context): Boolean = SwitchBook.get(context).let { it.setUp && it.on.isNotEmpty() }

    /** Whether a check now would do anything: a kind's time has come, or everything was asked for ([now]). */
    fun anythingDue(context: Context, at: Long = System.currentTimeMillis()): Boolean = active(context) && !Restore.holds(context) && SwitchBook.get(context).let { s ->
        everything || CopyKind.Apps in s.on && s.kinds[CopyKind.Apps] != null && s.filesLeft != 0 && !dev.nostafobic.qefto.cloud.BackupHolds.isHeld(context, dev.nostafobic.qefto.cloud.BackupHolds.APPS) || sources.any { it.kind in s.on && it.allowed(context) && due(it.kind, s.every, s.kinds[it.kind]?.at ?: 0L, at) }
    }

    /** The accounts that must be awake for a check. */
    fun accounts(context: Context): Set<String> = if (active(context)) setOf(SwitchBook.account(context)) else emptySet()

    /** Whether [kind] is due at [now], last up to date at [last]: contacts and apps once a day, calls and messages every three hours, unless it's set otherwise. */
    fun due(kind: CopyKind, every: Every, last: Long, now: Long): Boolean {
        return last <= 0 || last > now || now >= next(kind, every, last)
    }

    /** From when on [kind] is due again. A check runs each hour, never on the minute: a quarter of an hour early is on time. */
    fun next(kind: CopyKind, every: Every, last: Long): Long {
        val hours = when (every) { Every.Hours -> 3L; Every.Day -> 24L; Every.Auto -> if (kind == CopyKind.Calls || kind == CopyKind.Messages) 3L else 24L }
        return last + TimeUnit.HOURS.toMillis(hours) - TimeUnit.MINUTES.toMillis(15)
    }

    /** Set by [now]: the next check copies everything, due or not. */
    @Volatile private var everything = false

    /** Copies now, without waiting for the hour. False where it has to wait for Wi-Fi after all ("Only on Wi-Fi" holds). */
    fun now(context: Context): Boolean {
        everything = true
        CameraBackup.backUpNow(context)
        return !CameraBackup.settings(context).wifiOnly || PhoneFacts.unmetered(context)
    }

    /** This part of the shared check ([dev.nostafobic.qefto.cloud.CameraBackup.run]); it never stops the folders' part. */
    suspend fun pass(context: Context, stopped: () -> Boolean): Brought? = try {
        run(context, everything.also { everything = false }, stopped)
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        QeftoLog.w("switch", "The copies stopped: ${e.javaClass.simpleName}")
        SwitchBook.get(context).on.let { Brought(failed = it, tried = it.size) }
    }

    /**
     * The whole check is over: today's line in the week, or why there's none. [photos]: files that went up with the folders, [apps]: apps' files; a
     * folder backup that was cut short doesn't undo that Switch's own copies arrived. One kind that fails while others arrive
     * shows on its own tile, by its age.
     */
    fun passed(context: Context, own: Brought?, photos: Int, apps: Int = 0) {
        if (own == null) return
        if (own.waiting != null) { SwitchBook.missed(context, NightWatch.reason(context)); return }
        if (own.cut && own.tried == 0) return
        if (own.failed.isNotEmpty() && own.failed.size >= own.tried) { SwitchBook.missed(context, NightWatch.FAILED); return }
        SwitchBook.ran(context) { n -> n.copy(photos = n.photos + photos, contacts = n.contacts + (own.news[CopyKind.Contacts] ?: 0), calls = n.calls + (own.news[CopyKind.Calls] ?: 0),
            messages = n.messages + (own.news[CopyKind.Messages] ?: 0), apps = n.apps + (own.news[CopyKind.Apps] ?: 0) + apps) }
    }

    /** One check. [all]: whether it's due or not (Back up now, a first copy). Null when Switch isn't set up. */
    suspend fun run(context: Context, all: Boolean = false, stopped: () -> Boolean = { false }): Brought? {
        // A phone that's being brought back isn't copied half-way.
        if (!active(context) || Restore.holds(context)) return null
        val state = SwitchBook.get(context)
        val cloud = Cloud.of(context, SwitchBook.account(context, state))
        cloud.resume()
        if (!cloud.awaitReady(90_000)) return Brought(waiting = cloud.named)
        val engine = cloud.engine ?: return Brought(waiting = cloud.named)
        runCatching { engine.sync() }
        // The other accounts that hold something of this phone: its folders', and one its copies were in before. A new phone
        // that's signed in to only one of them must be able to ask for the others.
        val others = (CameraBackup.settings(context).let { s -> s.folders.mapNotNull { s.accountOf(it, CloudAccounts.all(context)) } } +
            CloudAccounts.all(context).filter { id -> Cloud.of(context, id).knownIndex()?.let { PhoneSets.of(it, state.id) } != null }).toSet() - cloud.accountId
        val brought = copy(context, engine, all, stopped, with = others.map { Cloud.of(context, it).named })
        if (brought.news.isNotEmpty()) cloud.changed()
        if (brought.failed.isEmpty()) runCatching { tell(context, cloud, others) }
        // The list of apps was just made, so what came with the phone is known.
        if (!stopped() && SwitchBook.get(context).kinds[CopyKind.Apps]?.at != state.kinds[CopyKind.Apps]?.at) try { AppFiles.dropOwn(context) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { QeftoLog.w("switch", "The phone's own apps' files couldn't be deleted: ${e.javaClass.simpleName}") }
        return brought
    }

    /** This phone as its set knows it. [with]: the other accounts that hold something of it; [folders] and [where] as in [PhoneCard]. */
    internal fun card(state: SwitchState, with: List<String> = emptyList(), folders: List<String>? = null, where: Map<String, List<String>> = emptyMap()) =
        PhoneCard(state.id, state.label, Build.VERSION.SDK_INT, state.created, with = with, folders = folders, where = where, model = SwitchBook.phoneLabel())

    /** Where [path] is on the phone's storage; a card's other storage has only its own name. */
    internal fun inside(path: String, root: String): String = if (path.startsWith("$root/")) path.removePrefix("$root/") else path.substringAfterLast('/')

    /** Each account's card names the others, the folders and who has what, so that a new phone can ask; written again only when that changed. */
    private suspend fun tell(context: Context, cloud: Cloud, others: Set<String>) {
        val state = SwitchBook.get(context)
        val settings = CameraBackup.settings(context)
        val ids = CloudAccounts.all(context)
        val all = (others + cloud.accountId).sorted()
        val root = dev.nostafobic.qefto.files.PhoneFiles.root.path
        val folders = settings.folders.map { inside(it, root) }.sorted()
        val where = LinkedHashMap<String, List<String>>()
        for (kind in CopyKind.entries) all.filter { id -> Cloud.of(context, id).knownIndex()?.let { PhoneSets.copies(it, state.id, kind).isNotEmpty() } == true }.takeIf { it.isNotEmpty() }?.let { some -> where[kind.key] = some.map { Cloud.of(context, it).named } }
        settings.folders.mapNotNull { settings.accountOf(it, ids) }.distinct().takeIf { it.isNotEmpty() }?.let { some -> some.map { Cloud.of(context, it).named }.let { where["photos"] = it; where["folders"] = it } }
        val words = listOf(all.joinToString(","), folders.joinToString("|"), where.toString(), state.label).joinToString(";")
        if (state.told == words) return
        var every = true
        for (id in all) {
            val one = Cloud.of(context, id)
            val engine = one.engine ?: run { one.resume(); if (one.awaitReady(60_000)) one.engine else null } ?: run { every = false; null } ?: continue
            val card = card(state, (all - id).map { Cloud.of(context, it).named }, folders, where)
            // Also in an account that only has its photos: a new phone may be signed in to that one alone.
            val set = PhoneSets.of(engine.index, state.id)
            if (set == null) PhoneSets.open(engine, card) else { PhoneSets.rename(engine, set, state.label); PhoneSets.describe(engine, set, card, System.currentTimeMillis()) }
            one.changed()
        }
        if (every) SwitchBook.update(context) { it.copy(told = words) }
    }

    /** The check itself, on [engine]. */
    internal suspend fun copy(context: Context, engine: CloudEngine, all: Boolean, stopped: () -> Boolean = { false }, with: List<String> = emptyList(), clock: () -> Long = System::currentTimeMillis): Brought {
        val state = SwitchBook.get(context)
        val due = sources.filter { it.kind in state.on && it.allowed(context) && (all || due(it.kind, state.every, state.kinds[it.kind]?.at ?: 0L, clock())) }
        val news = LinkedHashMap<CopyKind, Int>()
        var tried = 0
        var cut = false
        val failed = LinkedHashSet<CopyKind>()
        try {
            val set = if (due.isEmpty()) null else PhoneSets.open(engine, card(state, with))
            for ((i, source) in due.withIndex()) {
                if (stopped()) { cut = true; break }
                tried++
                going.value = Going(source.kind, i, due.size)
                val at = clock()
                try {
                    val copies = PhoneSets.copies(engine.index, state.id, source.kind)
                    val last = copies.firstOrNull()
                    var hurt = false
                    val taken = source.take(context) { readable(engine, copies).also { (_, first) -> hurt = !first && last != null }.first }
                    val sha = CloudCrypto.sha256().digest(taken.bytes).joinToString("") { "%02x".format(it) }
                    // The same as the copy that's in the cloud (and really is there, in this account or the one before it):
                    // only looked at, not sent again.
                    val same = !hurt && (last != null || source.kind in state.moved) && (state.kinds[source.kind]?.sha == sha || taken.empty)
                    if (!same) {
                        PhoneSets.put(engine, set!!, source.kind, at, taken.count, taken.bytes)
                        runCatching { PhoneSets.tidy(engine, state.id, source.kind, source.keep) }
                        news[source.kind] = taken.news
                    }
                    SwitchBook.update(context) { it.copy(kinds = it.kinds + (source.kind to KindState(at, taken.count, if (taken.empty) state.kinds[source.kind]?.sha ?: sha else sha)),
                        // A new list: whether an app's file has to follow is looked at anew.
                        filesLeft = if (source.kind == CopyKind.Apps) -1 else it.filesLeft) }
                    QeftoLog.i("switch", "${source.kind.key}: ${taken.count}, ${taken.bytes.size} bytes, ${if (same) "unchanged" else "sent"}")
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { failed += source.kind; QeftoLog.w("switch", "${source.kind.key} couldn't be copied: ${e.javaClass.simpleName}") }
            }
            replaced(context, engine)
        } finally { going.value = null }
        return Brought(news, failed, tried = tried, cut = cut)
    }

    /**
     * The newest of [copies] that can still be read, and whether it was the first. A damaged one is passed over, and the kind is
     * sent anew. No internet isn't damage: then this throws, or a history would be taken for empty and lose its deleted calls.
     */
    private suspend fun readable(engine: CloudEngine, copies: List<PhoneCopyFile>): Pair<ByteArray?, Boolean> {
        for ((i, copy) in copies.withIndex()) try { return PhoneSets.read(engine, copy.node).also { unzipped(it) } to (i == 0) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { if (!CheckRun.damaged(e)) throw e; QeftoLog.w("switch", "A damaged copy of ${copy.kind.key} was passed over") }
        return null to false
    }

    /** A clean copy is complete: the old set it replaces goes now, never sooner (N-449: there's never a day without one). */
    internal suspend fun replaced(context: Context, engine: CloudEngine) {
        val state = SwitchBook.get(context)
        if (state.replaces.isEmpty() && state.beside.isEmpty() || !complete(context, state)) return
        if (state.replaces.isNotEmpty()) {
            PhoneSets.drop(engine, state.replaces)
            // A part of it may be in another account.
            for (cloud in CloudAccounts.all(context).map { Cloud.of(context, it) }) if (cloud.engine !== engine && cloud.knownIndex()?.let { PhoneSets.of(it, state.replaces) } != null) {
                cloud.resume(); if (cloud.awaitReady(60_000)) runCatching { cloud.engine?.let { PhoneSets.drop(it, state.replaces) }; cloud.changed() }
            }
            QeftoLog.i("switch", "The older set went: the new one is complete")
        }
        SwitchBook.update(context) { it.copy(replaces = "", beside = "") }
    }

    /** How far a new copy beside an older one is, 0 to 1; null where there's none on its way. */
    internal fun redo(context: Context, state: SwitchState): Float? {
        if (state.replaces.isEmpty() && state.beside.isEmpty()) return null
        val want = sources.filter { it.kind in state.on }
        return if (want.isEmpty() || complete(context, state)) null else want.count { state.done(it.kind) } / want.size.toFloat()
    }

    /**
     * Every kind that's on has a copy of its own in this set; of the apps, their files too. One Android doesn't let Qefto read
     * isn't there, so an old set isn't given up for a new one without it: it stays until that's allowed, or turned off.
     */
    internal fun complete(context: Context, state: SwitchState): Boolean {
        val want = sources.filter { it.kind in state.on }.map { it.kind }
        return want.isNotEmpty() && want.all { state.done(it) } && (CopyKind.Apps !in want || state.filesLeft == 0 && state.filesFailed == 0)
    }
}
