package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.os.Build
import dev.nostafobic.qefto.QeftoLog
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.named
import dev.nostafobic.qefto.cloud.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/** One kind's content, packed. [count]: how many things, as the phone counts them; [news]: how many are new since last time, for the night's line. */
class Taken(val count: Int, val bytes: ByteArray, val news: Int = 0)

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
    internal var sources: List<CopySource> = listOf(ContactsCopy, CallsCopy)

    data class Going(val kind: CopyKind, val index: Int, val count: Int)
    private val going = MutableStateFlow<Going?>(null)
    /** The kind being copied now, null between checks. */
    val current: StateFlow<Going?> = going.asStateFlow()

    /** What a check brought: the kinds that changed, with how many new things each. */
    data class Brought(val news: Map<CopyKind, Int> = emptyMap(), val failed: Set<CopyKind> = emptySet(), val waiting: String? = null)

    /** Whether there's anything for a check to do on this phone. */
    fun active(context: Context): Boolean = SwitchBook.get(context).let { it.setUp && it.on.isNotEmpty() }

    /** The accounts that must be awake for a check. */
    fun accounts(context: Context): Set<String> = if (active(context)) setOf(SwitchBook.account(context)) else emptySet()

    /** Whether [kind] is due at [now], last up to date at [last]: contacts and apps once a day, calls and messages every three hours, unless it's set otherwise. */
    fun due(kind: CopyKind, every: Every, last: Long, now: Long): Boolean {
        if (last <= 0 || last > now) return true
        val hours = when (every) { Every.Hours -> 3L; Every.Day -> 24L; Every.Auto -> if (kind == CopyKind.Calls || kind == CopyKind.Messages) 3L else 24L }
        // A check runs each hour, never on the minute: a quarter of an hour early is on time.
        return now - last >= TimeUnit.HOURS.toMillis(hours) - TimeUnit.MINUTES.toMillis(15)
    }

    /** Set by [now]: the next check copies everything, due or not. */
    @Volatile private var everything = false

    /** Copies now, without waiting for the hour (Wi-Fi only still holds). */
    fun now(context: Context) { everything = true; dev.nostafobic.qefto.cloud.CameraBackup.runNow(context) }

    /** This part of the shared check ([dev.nostafobic.qefto.cloud.CameraBackup.run]); it never stops the folders' part. */
    suspend fun pass(context: Context, stopped: () -> Boolean): Brought? = try {
        run(context, everything.also { everything = false }, stopped)
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        QeftoLog.w("switch", "The copies stopped: ${e.javaClass.simpleName}")
        Brought(failed = SwitchBook.get(context).on)
    }

    /** The whole check is over: today's line in the nights, or why there's none. [photos]: files that went up with the folders. */
    fun passed(context: Context, own: Brought?, photos: Int, complete: Boolean) {
        if (own == null) return
        if (own.waiting != null) { SwitchBook.missed(context, NightWatch.reason(context)); return }
        if (!complete || own.failed.isNotEmpty()) return
        SwitchBook.ran(context) { n -> n.copy(photos = n.photos + photos, contacts = n.contacts + (own.news[CopyKind.Contacts] ?: 0), calls = n.calls + (own.news[CopyKind.Calls] ?: 0),
            messages = n.messages + (own.news[CopyKind.Messages] ?: 0), apps = n.apps + (own.news[CopyKind.Apps] ?: 0)) }
    }

    /** One check. [all]: whether it's due or not (Back up now, a first copy). Null when Switch isn't set up. */
    suspend fun run(context: Context, all: Boolean = false, stopped: () -> Boolean = { false }): Brought? {
        if (!active(context)) return null
        val state = SwitchBook.get(context)
        val cloud = Cloud.of(context, SwitchBook.account(context, state))
        cloud.resume()
        if (!cloud.awaitReady(90_000)) return Brought(waiting = cloud.named)
        val engine = cloud.engine ?: return Brought(waiting = cloud.named)
        runCatching { engine.sync() }
        // Where the photos and folders are, if that's another account: a new phone must be able to ask for it.
        val first = CloudAccounts.backupAccount(context)
        val brought = copy(context, engine, all, stopped, photosIn = if (first == cloud.accountId) "" else Cloud.of(context, first).named)
        if (brought.news.isNotEmpty()) cloud.changed()
        return brought
    }

    /** The check itself, on [engine]. */
    internal suspend fun copy(context: Context, engine: CloudEngine, all: Boolean, stopped: () -> Boolean = { false }, photosIn: String = "", clock: () -> Long = System::currentTimeMillis): Brought {
        val state = SwitchBook.get(context)
        val due = sources.filter { it.kind in state.on && it.allowed(context) && (all || due(it.kind, state.every, state.kinds[it.kind]?.at ?: 0L, clock())) }
        val news = LinkedHashMap<CopyKind, Int>()
        val failed = LinkedHashSet<CopyKind>()
        try {
            val set = if (due.isEmpty()) null else PhoneSets.open(engine, PhoneCard(state.id, state.label, Build.VERSION.SDK_INT, state.created, photosIn = photosIn))
            for ((i, source) in due.withIndex()) {
                if (stopped()) break
                going.value = Going(source.kind, i, due.size)
                val at = clock()
                try {
                    val last = PhoneSets.copies(engine.index, state.id, source.kind).firstOrNull()
                    val taken = source.take(context) { last?.let { PhoneSets.read(engine, it.node) } }
                    val sha = CloudCrypto.sha256().digest(taken.bytes).joinToString("") { "%02x".format(it) }
                    // The same as the copy that's in the cloud (and really is there): only looked at, not sent again.
                    val same = last != null && state.kinds[source.kind]?.sha == sha
                    if (!same) {
                        PhoneSets.put(engine, set!!, source.kind, at, taken.count, taken.bytes)
                        runCatching { PhoneSets.tidy(engine, state.id, source.kind, source.keep) }
                        news[source.kind] = taken.news
                    }
                    SwitchBook.update(context) { it.copy(kinds = it.kinds + (source.kind to KindState(at, taken.count, sha))) }
                    QeftoLog.i("switch", "${source.kind.key}: ${taken.count}, ${taken.bytes.size} bytes, ${if (same) "unchanged" else "sent"}")
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { failed += source.kind; QeftoLog.w("switch", "${source.kind.key} couldn't be copied: ${e.javaClass.simpleName}") }
            }
            replaced(context, engine)
        } finally { going.value = null }
        return Brought(news, failed)
    }

    /** A clean copy is complete: the old set it replaces goes now, never sooner (N-449: there's never a day without one). */
    internal suspend fun replaced(context: Context, engine: CloudEngine) {
        val state = SwitchBook.get(context)
        if (state.replaces.isEmpty() || !complete(context, state)) return
        PhoneSets.drop(engine, state.replaces)
        SwitchBook.update(context) { it.copy(replaces = "") }
        QeftoLog.i("switch", "The older set went: the new one is complete")
    }

    /** Every kind that's on, and that Android lets Qefto read, has a copy of its own in this set. */
    internal fun complete(context: Context, state: SwitchState): Boolean {
        val want = sources.filter { it.kind in state.on && it.allowed(context) }.map { it.kind }
        return want.isNotEmpty() && want.all { state.done(it) }
    }
}
