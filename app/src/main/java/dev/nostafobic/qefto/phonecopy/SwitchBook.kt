package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** What Switch copies itself; photos and folders are Cloud › Backup's. [key] names its files in the cloud and must never change. */
enum class CopyKind(val key: String, private val called: String, @param:DrawableRes val icon: Int, val piece: Piece) {
    Contacts("contacts", msg("Contacts"), R.drawable.ic_people, Piece.Contacts),
    Calls("calls", msg("Calls"), R.drawable.ic_call, Piece.Calls),
    Messages("messages", msg("Messages"), R.drawable.ic_chat, Piece.Messages),
    Apps("apps", msg("Apps"), R.drawable.ic_apps, Piece.Apps);

    val title: String get() = tr(called)

    companion object { fun of(key: String?): CopyKind? = entries.firstOrNull { it.key == key } }
}

/** How often it looks (docs/v3/02-switch-home.md › Settings). */
enum class Every(val key: String, private val called: String) {
    Auto("auto", msg("Auto")), Hours("3h", msg("Every 3 hours")), Day("day", msg("Once a day"));

    val title: String get() = tr(called)

    companion object { fun of(key: String?): Every = entries.firstOrNull { it.key == key } ?: Auto }
}

/** The last good copy of one kind: when it was last up to date ([at]), how many were in it, and its content's hash. */
@Immutable
data class KindState(val at: Long = 0L, val count: Int = 0, val sha: String = "")

/** What one day's checks brought; [why]: in words to tell, why there was none. */
@Immutable
data class Night(val day: String, val photos: Int = 0, val contacts: Int = 0, val calls: Int = 0, val messages: Int = 0, val apps: Int = 0, val ran: Boolean = false, val why: String = "") {
    val brought: Int get() = photos + contacts + calls + messages + apps
}

/** Everything Switch remembers on this phone. Nothing of a copy's content is here. */
@Immutable
data class SwitchState(
    /** This phone's own random name in the cloud; empty until Switch is set up. Never the model's: two phones of one model must not mix. */
    val id: String = "",
    /** What people see: the name they gave it, or the phone's model as it was at setup. */
    val label: String = "",
    val created: Long = 0L,
    val on: Set<CopyKind> = setOf(CopyKind.Contacts, CopyKind.Calls, CopyKind.Apps),
    val out: Set<Piece> = emptySet(),
    val every: Every = Every.Auto,
    /** The account this phone's copies go to, or "" for the one the folders go to. */
    val account: String = "",
    val kinds: Map<CopyKind, KindState> = emptyMap(),
    val lastRun: Long = 0L,
    val nights: List<Night> = emptyList(),
    /** An older set that goes once every kind of this one is there (a clean copy); empty otherwise. */
    val replaces: String = "",
    /** Calls deleted on the phone stay in the history. */
    val keepDeletedCalls: Boolean = true,
    /** What was already in another account when this phone's copies moved to the one they go to now: it isn't sent again. */
    val moved: Map<CopyKind, KindState> = emptyMap(),
    /** The accounts whose cards name each other, so a new phone with only one of them knows to ask ([PhoneCopy]). */
    val told: String = "",
    /** What people told the checkup, and its last answer. */
    val checked: Told = Told(),
    /** Apps left out on purpose, by package. */
    val appsOut: Set<String> = emptySet(),
    /** How many apps' files the next check still has to send; -1: look ([AppFiles]). */
    val filesLeft: Int = -1,
    /** How many of them couldn't be sent the last time; they're tried again with the next list. */
    val filesFailed: Int = 0,
    /** An older set of this phone that stays beside the new one; said until the new one is complete. */
    val beside: String = "",
    /** When this phone went on with a set it had before; its days begin here, not at [created]. */
    val since: Long = 0L,
) {
    val setUp: Boolean get() = id.isNotEmpty()

    /** Kinds that have a copy newer than the set itself. */
    fun done(kind: CopyKind): Boolean = (kinds[kind]?.at ?: 0L) >= created && created > 0
}

/** Keeps [SwitchState] on this phone, in the app's own preferences. */
object SwitchBook {
    private const val PREFS = "qefto.switch"
    private val now = MutableStateFlow<SwitchState?>(null)
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun state(context: Context): StateFlow<SwitchState> {
        get(context)
        @Suppress("UNCHECKED_CAST")
        return now.asStateFlow() as StateFlow<SwitchState>
    }

    @Synchronized fun get(context: Context): SwitchState = now.value ?: read(prefs(context).getString("state", null)).also { now.value = it }

    @Synchronized fun update(context: Context, change: (SwitchState) -> SwitchState): SwitchState {
        val next = change(get(context))
        if (next != now.value) { prefs(context).edit().putString("state", json(next).toString()).apply(); now.value = next }
        return next
    }

    /** The account this phone's copies go to: its own, or the one folders go to by default. */
    fun account(context: Context, state: SwitchState = get(context)): String =
        CloudAccounts.all(context).let { ids -> state.account.takeIf { it in ids } ?: ids.first() }

    /** Sets this phone up under a name of its own. A phone that has one keeps it. */
    fun setUp(context: Context, on: Set<CopyKind>, replaces: String = ""): SwitchState = update(context) { s ->
        if (s.setUp) s.copy(on = on) else s.copy(id = newId(), label = phoneLabel(), created = System.currentTimeMillis(), on = on, replaces = replaces)
    }

    /** The same phone after a reset: it goes on with the set it had. Its copies are made anew from now on; the ones there stay. */
    fun adopt(context: Context, id: String, label: String, created: Long, kinds: Map<CopyKind, KindState>, account: String, now: Long = System.currentTimeMillis()): SwitchState = update(context) { s ->
        SwitchState(id, label.ifEmpty { phoneLabel() }, created, on = kinds.keys.ifEmpty { s.on }, every = s.every, account = account, kinds = kinds, lastRun = kinds.values.maxOfOrNull { it.at } ?: 0L, since = now)
    }

    /** A new copy of this phone from nothing. The old one stays beside it, or goes once the new one is complete ([drop]). */
    fun startClean(context: Context, drop: Boolean, now: Long = System.currentTimeMillis()): SwitchState = update(context) { s ->
        if (!s.setUp) s else s.copy(id = newId(), created = now, since = now, kinds = emptyMap(), moved = emptyMap(), lastRun = 0L, told = "", filesLeft = -1, filesFailed = 0,
            replaces = if (drop) s.id else "", beside = if (drop) "" else s.id)
    }

    /** The copies go to [id] from now on. What the account before has stays there, and only what it doesn't have goes to this one. */
    fun keepIn(context: Context, id: String) = update(context) { s -> if (account(context, s) == id) s else s.copy(account = id, moved = s.kinds) }

    fun newId(): String = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Gives this phone another [name] ("" for its model's); its place in the cloud takes it with the next check. */
    fun rename(context: Context, name: String) = update(context) { s ->
        s.copy(label = name.replace(Regex("[\\p{Cntrl}/]"), " ").trim().take(40).trim().ifEmpty { phoneLabel() })
    }

    /** The phone as its maker calls it: what it's named until someone gives it another name ([rename]). */
    fun phoneLabel(): String = Build.MODEL.orEmpty().trim().ifBlank { "Android" }.let { model ->
        val maker = Build.MANUFACTURER.orEmpty().trim()
        if (maker.isBlank() || model.startsWith(maker, ignoreCase = true) || model.any { it == ' ' }) model else maker.replaceFirstChar { it.uppercase(Locale.ROOT) } + " " + model
    }.take(40)

    private fun day(at: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))

    /** A check finished at [at] and brought [change]; today's line in the last nights. */
    fun ran(context: Context, at: Long = System.currentTimeMillis(), change: (Night) -> Night = { it }) = update(context) { s ->
        val today = day(at)
        val line = change(s.nights.firstOrNull { it.day == today } ?: Night(today)).copy(ran = true, why = "")
        s.copy(lastRun = at, nights = (s.nights.filterNot { it.day == today } + line).sortedBy { it.day }.takeLast(NIGHTS_KEPT))
    }

    /** No check got through today, and why ([msg] words). Once one has, its line stays. */
    fun missed(context: Context, why: String, at: Long = System.currentTimeMillis()) = update(context) { s ->
        val today = day(at)
        val line = s.nights.firstOrNull { it.day == today }
        if (line?.ran == true) s else s.copy(nights = (s.nights.filterNot { it.day == today } + Night(today, why = why)).sortedBy { it.day }.takeLast(NIGHTS_KEPT))
    }

    /** The last seven days, oldest first; a day without a line is one nothing ran on. Days before the setup are left out. */
    fun week(s: SwitchState, at: Long = System.currentTimeMillis()): List<Pair<Long, Night>> = (6 downTo 0).map { back -> at - TimeUnit.DAYS.toMillis(back.toLong()) }
        .filter { day(it) >= day(maxOf(s.created, s.since)) }.map { time -> time to (s.nights.firstOrNull { it.day == day(time) } ?: Night(day(time))) }

    private const val NIGHTS_KEPT = 30

    internal fun json(s: SwitchState): JSONObject = JSONObject().put("v", 1).put("id", s.id).put("label", s.label).put("created", s.created)
        .put("on", JSONArray(s.on.map { it.key }.sorted())).put("out", JSONArray(s.out.map { it.key }.sorted())).put("every", s.every.key).put("account", s.account)
        .put("kinds", kinds(s.kinds)).put("moved", kinds(s.moved)).put("told", s.told).put("check", checked(s.checked))
        .put("appsOut", JSONArray(s.appsOut.sorted())).put("filesLeft", s.filesLeft).put("filesFailed", s.filesFailed).put("beside", s.beside).put("since", s.since)
        .put("lastRun", s.lastRun).put("replaces", s.replaces).put("keepDeletedCalls", s.keepDeletedCalls)
        .put("nights", JSONArray(s.nights.map { n -> JSONObject().put("d", n.day).put("p", n.photos).put("c", n.contacts).put("l", n.calls).put("m", n.messages).put("a", n.apps).put("ok", n.ran).put("why", n.why) }))

    private fun kinds(all: Map<CopyKind, KindState>) = JSONObject().also { o -> all.forEach { (k, v) -> o.put(k.key, JSONObject().put("at", v.at).put("count", v.count).put("sha", v.sha)) } }
    private fun checked(t: Told) = JSONObject().put("typed", times(t.typed)).put("said", times(t.said)).put("skipped", JSONArray(t.skipped.sorted())).put("at", t.at).put("open", JSONArray(t.open.sorted()))
    private fun times(all: Map<String, Long>) = JSONObject().also { o -> all.forEach { (k, v) -> o.put(k, v) } }
    private fun checked(o: JSONObject?): Told = if (o == null) Told() else {
        fun times(key: String) = o.optJSONObject(key)?.let { t -> t.keys().asSequence().associateWith { t.optLong(it) } }.orEmpty()
        fun words(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapTo(LinkedHashSet<String>()) { a.getString(it) } }.orEmpty()
        Told(times("typed"), times("said"), words("skipped"), o.optLong("at"), words("open"))
    }
    private fun kinds(o: JSONObject?): Map<CopyKind, KindState> = CopyKind.entries.mapNotNull { k -> o?.optJSONObject(k.key)?.let { k to KindState(it.optLong("at"), it.optInt("count"), it.optString("sha")) } }.toMap()

    internal fun read(text: String?): SwitchState = runCatching {
        val o = JSONObject(text ?: return SwitchState())
        fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        SwitchState(o.optString("id"), o.optString("label"), o.optLong("created"), list("on").mapNotNullTo(LinkedHashSet()) { CopyKind.of(it) },
            list("out").mapNotNullTo(LinkedHashSet()) { k -> Piece.entries.firstOrNull { it.key == k } }, Every.of(o.optString("every")), o.optString("account"),
            kinds(o.optJSONObject("kinds")),
            o.optLong("lastRun"), o.optJSONArray("nights")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { n ->
                Night(n.getString("d"), n.optInt("p"), n.optInt("c"), n.optInt("l"), n.optInt("m"), n.optInt("a"), n.optBoolean("ok"), n.optString("why")) } }.orEmpty(),
            o.optString("replaces"), o.optBoolean("keepDeletedCalls", true), kinds(o.optJSONObject("moved")), o.optString("told"), checked(o.optJSONObject("check")),
            list("appsOut").toSet(), o.optInt("filesLeft", -1), o.optInt("filesFailed"), o.optString("beside"), o.optLong("since"))
    }.getOrDefault(SwitchState())

    /** Switch is off on this phone, as before its setup. */
    fun forget(context: Context) = update(context) { SwitchState() }

    internal fun resetForTest(context: Context) { prefs(context).edit().clear().commit(); now.value = null }
}
