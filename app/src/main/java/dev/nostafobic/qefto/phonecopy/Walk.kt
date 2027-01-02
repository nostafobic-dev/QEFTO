package dev.nostafobic.qefto.phonecopy

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/*
 * 3.0.0-rc2 (N-457): the checkup as one movement. A light walks once around the phone, past its six tiles and the five checks
 * in its dock, and everything on screen is worked out from one number: how far it has come ([Walk.u]). So nothing can start
 * over, jump or stand still. The numbers stay real: work that takes longer slows the light down. This file is the movement,
 * without Android; WalkFigure.kt draws it, CheckRun.kt does the work.
 */

/** One stop of the light, in the order it comes past them: up the left side, down the right, and back along the dock. */
enum class Step(val check: CheckId, val piece: Piece? = null) {
    Way(CheckId.Way), Telegram(CheckId.Telegram),
    Calls(CheckId.People, Piece.Calls), Contacts(CheckId.People, Piece.Contacts), Photos(CheckId.Photos, Piece.Photos),
    Folders(CheckId.Folders, Piece.Folders), Messages(CheckId.Messages, Piece.Messages), Apps(CheckId.Apps, Piece.Apps),
    Google(CheckId.Google), Codes(CheckId.Codes), WhatsApp(CheckId.WhatsApp), Proof(CheckId.Proof);

    val title: String get() = piece?.title ?: check.title

    /** It waits for an answer from Telegram, not for this phone. */
    val asks: Boolean get() = this == Telegram || this == Calls || this == Contacts || this == Proof

    companion object {
        /** The dock, from the left. */
        internal val DOCK = listOf(Way, Telegram, WhatsApp, Codes, Google)

        /** The stops for [checks]: what isn't checked on this phone has none. */
        fun plan(checks: List<CheckId>): List<Step> = entries.filter { it.check in checks }

        fun of(piece: Piece): Step = entries.first { it.piece == piece }

        /** Where each of the dock's tiles has its middle, for those that are there: together in the dock's middle. */
        internal fun docked(steps: List<Step>): Map<Step, Offset> = DOCK.filter { it in steps }.let { here ->
            here.withIndex().associate { (i, s) -> s to Offset(MIDDLE + (i - (here.size - 1) / 2f) * 1.91f, 19.44f) }
        }

        private const val MIDDLE = 5.6f

        /** The light's place at each of [steps], in the figure's units. The test files have no tile: it's the whole phone then. */
        internal fun places(steps: List<Step>): List<Offset> = docked(steps).let { dock -> steps.map { s -> s.piece?.docked?.center ?: dock[s] ?: Offset(MIDDLE, 10.04f) } }
    }
}

/** How one step stands: [done] of [of] things looked at, how much of it is safe so far, and its [mark] once its real work is over. */
@Immutable
data class Stand(val done: Int = 0, val of: Int = 0, val part: Float = 0f, val mark: Mark? = null, val words: String = "")

/** 0 before [a], 1 after [b], and softly in between. */
internal fun soft(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
internal fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t
/** Up from [a] to [b], down again from [c] to [d]. */
internal fun swell(a: Float, b: Float, c: Float, d: Float, x: Float): Float = soft(a, b, x) * (1f - soft(c, d, x))

@Stable
internal class Walk(steps: List<Step> = emptyList(), stands: Map<Step, Stand> = emptyMap(), /** The answer is there already: no walk. */ over: Boolean = false, /** Motion is turned off: each step is simply done. */ val calm: Boolean = false) {
    var steps by mutableStateOf(steps); private set
    /** How far the light has come, in steps. */
    var u by mutableFloatStateOf(if (over) steps.size.toFloat() else 0f); private set
    /** How far the phone has become the top of the answer, 0 to 1. */
    var v by mutableFloatStateOf(if (over) 1f else 0f); private set
    /** The dock and the words, which are known a moment after the page is there. */
    var there by mutableFloatStateOf(if (over) 1f else 0f); private set
    /** Every step is behind the light; the answer may be made ready. */
    var answering by mutableStateOf(over); private set
    /** Someone tapped: a little faster from here on. Nothing is skipped. */
    var hurried by mutableStateOf(false); private set
    /** How much the light is held back by work that isn't done, and what shows that it's alive meanwhile. */
    var breath by mutableFloatStateOf(0f); private set
    /** It has waited for the same step for a while. */
    var waits by mutableStateOf(false); private set

    private var speed = 1f
    private var clock = 0f
    private var held = 0f
    private var rests = 0
    private val parts = Step.entries.associateWith { s -> mutableFloatStateOf(stands[s]?.part ?: 0f) }

    val n: Int get() = steps.size
    /** The step the light is on. */
    val at: Int get() = floor(u).toInt().coerceIn(0, (n - 1).coerceAtLeast(0))

    fun hurry() { hurried = true }

    // ---- The movement --------------------------------------------------------------------------------------------------------

    /** Where the light may go now: up to the first step whose real work isn't over, and into it as far as that has come. */
    private fun end(stands: Map<Step, Stand>, ready: Boolean): Float {
        for (j in at until n) {
            val s = stands[steps[j]]
            if (s?.mark != null) continue
            return j + if (s == null || s.of <= 0) HOLD else maxOf(FIRST, COUNT_FROM + (COUNT_TO - COUNT_FROM) * unsoft((if (steps[j] == Step.Proof) s.done - 1 else s.done).toFloat() / s.of))
        }
        return if (ready) n.toFloat() else n - 0.1f
    }

    /** One picture further: [dt] seconds after the last one. [ready]: the whole answer is known. */
    fun move(dt: Float, going: List<Step>, stands: Map<Step, Stand>, ready: Boolean) {
        if (steps != going && u == 0f) steps = going
        if (steps.isEmpty()) return
        there = (there + dt / 0.3f).coerceAtMost(1f)
        settle(dt, stands)
        if (u >= n) {
            // The answer's page is put together while everything rests; only then it moves.
            if (!answering) { answering = true; return }
            if (rests < 2) { rests++; return }
            breath = 0f
            v = if (calm) 1f else (v + dt / ANSWER_S).coerceAtMost(1f)
            return
        }
        val end = end(stands, ready)
        val full = if (hurried) HURRIED else if (ready) EARLY else 1f
        val want = if (end >= n) full else full * ((end - u) / BRAKE).coerceIn(if (u < end) CREEP else 0f, 1f)
        speed += (want - speed) * (dt * 5f).coerceAtMost(1f)
        u = maxOf(u, minOf(end, u + dt * speed * n / SECONDS))
        // Held back: the light breathes, so that a slow answer never looks like a frozen page.
        clock += dt
        val slow = (1f - speed / 0.4f).coerceIn(0f, 1f)
        breath = if (calm) 0f else slow * (0.5f - 0.5f * cos(clock * 2.6f))
        held = if (speed < 0.2f) held + dt else 0f
        waits = held > LONG_S
    }

    /** The tiles follow what's found out, softly: a number that arrives late doesn't make one jump. */
    fun settle(dt: Float, stands: Map<Step, Stand>) {
        for (s in steps) {
            val part = parts.getValue(s)
            val to = stands[s]?.part ?: 0f
            val now = part.floatValue
            if (now != to) part.floatValue = if (calm || abs(to - now) < 0.004f) to else now + (to - now) * (dt * 7f).coerceAtMost(1f)
        }
    }
    fun settled(stands: Map<Step, Stand>): Boolean = steps.all { parts.getValue(it).floatValue == (stands[it]?.part ?: 0f) }

    /** Walks until the answer stands. [now]: what the work has found so far, and whether it's all there. */
    suspend fun go(now: () -> Triple<List<Step>, Map<Step, Stand>, Boolean>) {
        var last = 0L
        while (v < 1f) withFrameNanos { t ->
            // A page that was away for a while goes on from where it was.
            val dt = if (last == 0L) 0f else ((t - last) / 1e9f).coerceIn(0f, 0.05f)
            last = t
            val (steps, stands, ready) = now()
            move(dt, steps, stands, ready)
        }
    }

    suspend fun settle(stands: Map<Step, Stand>) {
        var last = 0L
        while (!settled(stands)) withFrameNanos { t -> settle(if (last == 0L) 0f else ((t - last) / 1e9f).coerceIn(0f, 0.05f), stands); last = t }
    }

    // ---- What's drawn from it ------------------------------------------------------------------------------------------------

    /** How far the light is through step [j]: below 0 not there yet, above 1 past it. */
    fun inside(j: Int): Float = if (calm) (if (j < at || u >= n) 1f else 0f) else u - j

    /** How far step [j]'s tile stands out of the phone. Two beside each other never do together. */
    fun up(j: Int): Float = if (calm) 0f else (1f - soft(0.24f, 0.66f, abs(u - j - 0.5f))) * (1f - soft(0f, 0.1f, v))

    /** How full step [j]'s tile is, and how far it has turned into the solid one that means safe. */
    fun level(j: Int): Pair<Float, Float> {
        val part = parts.getValue(steps[j]).floatValue
        val got = soft(0.14f, 0.84f, inside(j))
        return got * part to if (part >= 1f) soft(0.8f, 1f, got) else 0f
    }

    /** How far the line around the phone has come. */
    val round: Float get() = if (n == 0) 0f else if (calm) inside0() else u / n
    private fun inside0() = if (u >= n) 1f else at / n.toFloat()

    /** The light's middle: a curve through the steps' middles, slower at each, and never at rest on the way. */
    fun light(): Offset {
        if (n == 0) return Offset.Zero
        val p = where().second
        fun of(i: Int) = p[i.coerceIn(0, n - 1)]
        val q = (u - 0.5f).coerceIn(0f, n - 1f)
        val i = floor(q).toInt()
        val f = q - i
        val t = mix(f, soft(0f, 1f, f), 0.62f)
        fun along(k: (Offset) -> Float): Float {
            val a = k(of(i - 1)); val b = k(of(i)); val c = k(of(i + 1)); val d = k(of(i + 2))
            return 0.5f * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - a - 3 * c + d) * t * t * t)
        }
        return Offset(along { it.x }, along { it.y })
    }
    private var placed: Triple<List<Step>, List<Offset>, Map<Step, Offset>> = Triple(emptyList(), emptyList(), emptyMap())
    private fun where() = if (placed.first === steps) placed else Triple(steps, Step.places(steps), Step.docked(steps)).also { placed = it }
    /** Where each of the dock's tiles stands. */
    val dock: Map<Step, Offset> get() = where().third

    /** How bright the light is. */
    val shine: Float get() = if (calm || n == 0) 0f else soft(0f, 0.3f, u) * (1f - soft(n - 0.5f, n.toFloat(), u)) * (1f - 0.4f * breath)

    /** The words under the phone for step [j]: how clear, and how far from their place, in dp. */
    fun word(j: Int): Pair<Float, Float> {
        val f = u - j
        if (calm) return (if (j == at && !answering) 1f else 0f) to 0f
        val come = if (j == 0) 1f else soft(-0.05f, 0.11f, f)
        val gone = if (j == n - 1) soft(0f, 0.2f, v) else soft(0.91f, 1.03f, f)
        val from = if (j == 0) 0f else 12f * (1f - soft(-0.05f, 0.14f, f))
        return come * (1f - gone) * there to from - if (j < n - 1) 12f * soft(0.89f, 1.03f, f) else 0f
    }

    /** What's counted under the phone: as fast as it can be read, and never more than is really done. */
    fun count(j: Int, stand: Stand): Int = minOf(stand.done, ceil(stand.of * soft(COUNT_FROM, COUNT_TO, u - j)).toInt()).coerceAtLeast(1)

    internal companion object {
        /** The whole walk, however many steps this phone has. */
        const val SECONDS = 10f
        /** Then the phone goes to its place above the answer. */
        const val ANSWER_S = 1.15f
        /** A little faster once all the real work is done, and after a tap. */
        const val EARLY = 1.2f
        const val HURRIED = 1.45f
        /** How far into a step the light goes before its answer is there: its icon is still at it then. */
        private const val HOLD = 0.5f
        private const val FIRST = 0.3f
        private const val COUNT_FROM = 0.08f
        private const val COUNT_TO = 0.8f
        private const val BRAKE = 0.35f
        private const val CREEP = 0.04f
        private const val LONG_S = 4f

        /** The other way round: where [soft] has come to [y]. */
        internal fun unsoft(y: Float): Float = 0.5f - sin(asin(1f - 2f * y.coerceIn(0f, 1f)) / 3f)
    }

    /** Tests: the light at [u], the answer at [v]. */
    internal fun setForTest(u: Float, v: Float = 0f) { this.u = u; this.v = v; there = 1f; answering = u >= n && v > 0f }
}
