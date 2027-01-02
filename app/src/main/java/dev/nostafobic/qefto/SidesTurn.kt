package dev.nostafobic.qefto

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * 3.0.0 (docs/v3/14-fifth-side.md): a piece of the open logo with one more side on its back. A finger that rests on it
 * makes it grow and lean; letting go then, or a flick outwards, turns it over, and the side on its back opens.
 * SidesMenu.kt draws it and follows the finger; here are its times, its geometry and the flick, without a screen.
 */

/**
 * How long the logo is held before the menu opens (N-455, measured in a recording of a real hand). Someone who set a longer hold in
 * Android's accessibility settings keeps theirs.
 */
internal const val SIDES_HOLD_MS = 220
internal fun sidesHold(system: Long): Long = if (system > 500L) system else SIDES_HOLD_MS.toLong()

/** How long a finger rests on such a piece before it starts to grow, and until it's ready to turn. Letting go before that picks the side in front, as on every piece. */
internal const val SIDES_REST_MS = 80
internal const val SIDES_READY_MS = 320

/** How far a resting finger may wander before its rest starts over, and how far once the piece has begun to grow (a fingertip's tremble). */
internal val SIDES_TREMBLE = 10.dp
internal val SIDES_TREMBLE_GROWN = 18.dp

/** The turn itself, how long the side from the back is looked at before it opens, and how the turn runs. */
internal const val SIDES_TURN_MS = 280
internal const val SIDES_TURN_LOOK_MS = 0
internal val SidesTurnEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

/** How far a piece that's ready leans, in degrees, and how much bigger it is than one just touched. */
internal const val SIDES_TILT = 34f
internal const val SIDES_REST_SWELL = 0.14f

/** Half a piece's thickness and how far away the eye is, in the mark's 100 units. */
internal const val SIDES_THICK = 1.3f
internal const val SIDES_FAR = 380f

/** How far the side behind shows past its piece's outer edge, and how much further once it's ready, in the mark's units. */
internal const val SIDES_BEHIND = 3f
internal const val SIDES_BEHIND_READY = 2.5f

/** A quick swipe outwards on a piece of the open menu turns it: how far and how soon. And how fast a flick is, in dp per ms. */
internal val SIDES_SWIPE = 28.dp
internal const val SIDES_SWIPE_MS = 320L
internal const val SIDES_FLICK = 0.45f

/** The three ways a piece can be seen on the back: [degrees] of a turn past a right angle show it. */
internal fun showsBack(degrees: Float): Boolean = degrees > 90f

/**
 * The turn about a piece's own edge, as the nine values of an [android.graphics.Matrix]: what lies in its plane (in the
 * mark's 100 units) turned by [degrees] about the line through [about] that runs along its outer edge, the edge leaving the
 * eye. [out] is the way out from that edge (one unit long), [depth] how far in front of the piece's middle the plane lies, and
 * [far] how far away the eye is.
 */
internal fun turnMatrix(out: Offset, about: Offset, degrees: Float, depth: Float = 0f, far: Float = SIDES_FAR): FloatArray {
    val a = degrees * PI.toFloat() / 180f
    val c = cos(a); val s = sin(a)
    val along = Offset(-out.y, out.x)
    // Along the edge nothing changes; across it, it narrows by the cosine, and what goes away from the eye gets smaller.
    val m00 = along.x * along.x + c * out.x * out.x
    val m01 = along.x * along.y + c * out.x * out.y
    val m11 = along.y * along.y + c * out.y * out.y
    val w0 = out.x * s / far
    val w1 = out.y * s / far
    val w2 = 1f - depth * c / far
    val tx = out.x * depth * s - m00 * about.x - m01 * about.y
    val ty = out.y * depth * s - m01 * about.x - m11 * about.y
    val tw = w2 - w0 * about.x - w1 * about.y
    return floatArrayOf(
        m00 + about.x * w0, m01 + about.x * w1, tx + about.x * tw,
        m01 + about.y * w0, m11 + about.y * w1, ty + about.y * tw,
        w0, w1, tw,
    )
}

/** Where [p] comes to lie by [m] ([turnMatrix]). */
internal fun turned(m: FloatArray, p: Offset): Offset {
    val w = m[6] * p.x + m[7] * p.y + m[8]
    return Offset((m[0] * p.x + m[1] * p.y + m[2]) / w, (m[3] * p.x + m[4] * p.y + m[5]) / w)
}

/** The finger's last places with their times, for the speed it's let go of with. */
internal class FingerTrack {
    private val places = ArrayDeque<Pair<Offset, Long>>()

    fun clear() = places.clear()

    /** When it was last seen; 0 where nobody says. */
    val last: Long get() = places.lastOrNull()?.second ?: 0L

    fun add(at: Offset, time: Long) {
        places.addLast(at to time)
        while (places.size > 24) places.removeFirst()
    }

    /** Pixels per ms over its last 90 ms when it lifts at [now]; none for one that had stopped before. */
    fun speed(now: Long): Offset {
        val last = places.lastOrNull() ?: return Offset.Zero
        if (now - last.second > 60) return Offset.Zero
        val first = places.firstOrNull { last.second - it.second <= 90 } ?: return Offset.Zero
        val ms = last.second - first.second
        return if (ms <= 0) Offset.Zero else (last.first - first.first) / ms.toFloat()
    }

    /** Whether it's let go of at [now] with a flick towards [out] (one unit long); [density] is pixels per dp. */
    fun flicked(out: Offset, now: Long, density: Float): Boolean = speed(now).let { it.x * out.x + it.y * out.y } > SIDES_FLICK * density
}

/** Whether a finger that went down and is now [moved] away, [ms] later, has swiped outwards ([out]) on a piece. */
internal fun swipedOut(moved: Offset, ms: Long, out: Offset, far: Float): Boolean {
    val distance = moved.getDistance()
    return ms < SIDES_SWIPE_MS && distance > far && moved.x * out.x + moved.y * out.y > distance * 0.5f
}
