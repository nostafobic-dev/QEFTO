package dev.nostafobic.qefto.phonecopy

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import dev.nostafobic.qefto.design.LocalIconStyle
import dev.nostafobic.qefto.design.PhosphorIcons
import kotlin.math.PI
import kotlin.math.sin

/*
 * 3.0.0-rc2 (N-457): the phone of the checkup, drawn from the [Walk]: its tiles, the dock with the checks that aren't on the
 * phone, the light, the line that closes around it, and the test file that leaves it and comes back. All of it is read while
 * drawing, so a movement never recomposes the page.
 */

/** How the phone stands at this moment of the walk: one slow turn through all of it, and on into the answer. */
internal fun Walk.pose(unit: Dp): PhonePose {
    val e = soft(0f, 0.6f, v)
    val turned = if (calm) 1f else soft(0f, 1f, round)
    return PhonePose(mix(10f, 6f, e), mix(-25f, -13f, turned) + e, mix(2.4f, 1.4f, e), unit)
}

/** [stands]: how each step came out; [gold]: how much the closed line stays in the theme's colour once the answer is there. */
@Composable
internal fun WalkFigure(walk: Walk, stands: Map<Step, Stand>, unit: Dp, modifier: Modifier = Modifier, gold: () -> Float = { 1f }) {
    val icons = Piece.entries.associateWith { painterResource(PhosphorIcons.of(it.icon, LocalIconStyle.current)) }
    val c = figureColours()
    val (w, h) = PhonePose.Work.at(unit).room()
    Canvas(modifier.size(w, h)) {
        val one = unit.toPx()
        val middle = figureMiddle(size, one)
        val pose = walk.pose(unit)
        val steps = walk.steps
        val dock = walk.dock
        body(pose, one, middle, c)
        // The dock's bar, and what stands in it.
        if (walk.there > 0f) inPlane(pose, 0f, one, middle) { drawRoundRect(c.ink.copy(alpha = 0.08f * walk.there), Offset(0.94f, 18.19f), Size(9.32f, 2.5f), CornerRadius(1f)) }
        fun tile(j: Int, piece: Piece) {
            val (level, solid) = if (j < 0) 0f to 0f else walk.level(j)
            tile(piece, pose, one, middle, level, stands[Step.of(piece)]?.mark == Mark.Out, false, c, icons.getValue(piece), if (j < 0) 0f else walk.up(j), piece.docked, solid, high = 0.8f, grown = 0.02f)
        }
        fun docked(j: Int, step: Step) { dock[step]?.let { docked(step, pose, one, middle, it, walk.inside(j), walk.up(j), walk.there, stands[step]?.mark, c) } }
        for (piece in Piece.entries) { val j = steps.indexOf(Step.of(piece)); if (j < 0 || walk.up(j) <= 0f) tile(j, piece) }
        steps.forEachIndexed { j, s -> if (walk.up(j) <= 0f) docked(j, s) }
        val round = walk.round
        if (round > 0f) {
            val thin = soft(0.05f, 0.45f, walk.v) * (1f - gold())
            inPlane(pose, 0.02f, one, middle) { case(round, lerp(c.accent, c.ink.copy(alpha = 0.46f), thin), mix(0.3f, 0.1f, thin)) }
        }
        steps.forEachIndexed { j, s -> if (walk.up(j) > 0f) { s.piece?.let { tile(j, it) }; docked(j, s) } }
        val shine = walk.shine
        if (shine > 0f) inPlane(pose, 0.1f, one, middle) {
            val at = walk.light()
            clipPath(screen()) { drawCircle(Brush.radialGradient(0f to c.light.copy(alpha = c.light.alpha * shine), 1f to c.light.copy(alpha = 0f), center = at, radius = 5.5f), 5.5f, at) }
        }
        // Over the raised ones too, so that nothing changes at the moment one leaves the screen.
        glass(pose, one, middle)
        if (!walk.calm && steps.lastOrNull() == Step.Proof) sent(walk.u - walk.n + 1, walk.breath, pose, one, middle, c, icons.getValue(Piece.Photos))
    }
}

private val TILE = Size(1.66f, 1.66f)
private const val ROUND = 0.52f

/**
 * One check in the dock at [f] of its step. From .08 to .64 its icon does what the check does; then all five end the same way:
 * the tile is full and in its colour, and a tick or an exclamation mark is drawn. That's how you see that it's done.
 */
private fun DrawScope.docked(step: Step, pose: PhonePose, unit: Float, middle: Offset, center: Offset, f: Float, up: Float, there: Float, mark: Mark?, c: FigureColours) = inPlane(pose, 0.7f * up, unit, middle) {
    val at = Rect(center - Offset(TILE.width / 2f, TILE.height / 2f), TILE)
    val round = CornerRadius(ROUND)
    val done = if (mark == null) 0f else soft(0.66f, 0.86f, f)
    val (fill, ink) = when (mark) {
        Mark.Safe -> c.accent to c.onAccent
        Mark.Said -> lerp(c.background, c.accent, 0.62f) to c.onAccent
        Mark.Not -> lerp(c.background, c.caution, 0.24f) to c.caution
        else -> lerp(c.background, c.ink, 0.3f) to c.ink
    }
    withTransform({ scale(1f + 0.16f * up, 1f + 0.16f * up, center) }) {
        if (up > 0f) for (i in 1..3) drawRoundRect(Color.Black.copy(alpha = 0.07f * up), at.topLeft + Offset(-0.08f * i, 0.25f - 0.08f * i), Size(at.width + 0.16f * i, at.height + 0.16f * i), CornerRadius(ROUND + 0.08f * i))
        drawRoundRect(lerp(lerp(c.screen, c.ink, 0.14f), c.raised, up), at.topLeft, at.size, round, alpha = there)
        clipPath(Path().apply { addRoundRect(RoundRect(at, round)) }) {
            val full = soft(0.1f, 0.7f, f)
            if (full > 0f) drawRect(lerp(lerp(c.background, c.ink, 0.3f), fill, done), Offset(at.left, at.bottom - at.height * full), Size(at.width, at.height * full))
            // In the icon's own 256 units, 1.05 of the phone's wide.
            withTransform({ translate(center.x, center.y); scale(SMALL, SMALL, Offset.Zero); translate(-128f, -128f) }) {
                val seen = (1f - soft(0.62f, 0.76f, f)) * there
                val line = soft(0.72f, 0.96f, f)
                if (seen > 0f) withTransform({ val s = 1f - 0.3f * soft(0.62f, 0.78f, f); scale(s, s, Center) }) { act(step, f, lerp(c.ink, ink, done), seen) }
                if (line > 0f && mark != null) mark(mark, line, ink)
            }
        }
        if (mark == Mark.Not && done > 0f) drawRoundRect(c.caution.copy(alpha = done), at.topLeft + Offset(0.05f, 0.05f), Size(at.width - 0.1f, at.height - 0.1f), CornerRadius(ROUND - 0.05f), style = Stroke(0.1f))
    }
}

private const val SMALL = 1.05f / 256f
private val Center = Offset(128f, 128f)
private val Thin = Stroke(12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val Thick = Stroke(26f, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** The tick, the exclamation mark, or the dash of one that was left out, drawn as far as [line] goes. */
private fun DrawScope.mark(mark: Mark, line: Float, ink: Color) {
    when (mark) {
        Mark.Safe, Mark.Said -> drawPath(DockShapes.part(DockShapes.tick, line), ink, style = Thick)
        Mark.Not -> {
            drawLine(ink, Offset(128f, 64f), Offset(128f, 64f + 82f * soft(0f, 0.7f, line)), 26f, StrokeCap.Round)
            drawCircle(ink, 16f, Offset(128f, 190f), alpha = soft(0.7f, 1f, line))
        }
        else -> drawLine(ink, Offset(80f, 128f), Offset(80f + 96f * line, 128f), 26f, StrokeCap.Round, alpha = 0.7f)
    }
}

/** What each icon does while its check is on, in 256 units. */
private fun DrawScope.act(step: Step, f: Float, ink: Color, alpha: Float) {
    when (step) {
        // Into the lock, a turn, and out again.
        Step.Way -> { val into = swell(0.08f, 0.2f, 0.52f, 0.64f, f); val turn = swell(0.2f, 0.34f, 0.4f, 0.54f, f)
            withTransform({ translate(-20f * into, 20f * into); rotate(-82f * turn, Center) }) { drawPath(DockShapes.key, ink, alpha) } }
        // It flies off with the question and comes back with the answer.
        Step.Telegram -> { val way = if (f < 0.27f) 300f * soft(0.06f, 0.28f, f) else -300f * (1f - soft(0.26f, 0.6f, f))
            withTransform({ translate(way, -way) }) { drawPath(DockShapes.plane, ink, alpha) } }
        // How old is its own backup? A clock that runs back.
        Step.WhatsApp -> { val clock = swell(0.08f, 0.18f, 0.54f, 0.64f, f); val back = soft(0.1f, 0.6f, f)
            drawPath(DockShapes.bubble, ink, alpha)
            if (clock < 1f) drawPath(DockShapes.handset, ink, alpha * (1f - clock))
            if (clock > 0f) {
                withTransform({ rotate(-900f * back, Center) }) { drawLine(ink, Center, Offset(128f, 84f), 12f, StrokeCap.Round, alpha = alpha * clock) }
                withTransform({ rotate(-75f * back, Center) }) { drawLine(ink, Center, Offset(158f, 128f), 12f, StrokeCap.Round, alpha = alpha * clock) }
            } }
        // An app that locks its codes: open, and shut again.
        Step.Codes -> {
            withTransform({ translate(0f, -34f * swell(0.1f, 0.28f, 0.42f, 0.6f, f)) }) { drawPath(DockShapes.shackle, ink, alpha, Thin) }
            drawRoundRect(ink, Offset(40f, 88f), Size(176f, 128f), CornerRadius(10f), Thin, alpha)
            drawCircle(ink, 10f, Offset(128f, 152f), alpha) }
        // Qefto can't see this one, so it asks.
        Step.Google -> { val ask = swell(0.08f, 0.18f, 0.58f, 0.66f, f)
            if (ask < 1f) drawPath(DockShapes.g, ink, alpha * (1f - ask))
            if (ask > 0f) { drawPath(DockShapes.part(DockShapes.question, soft(0.12f, 0.4f, f)), ink, alpha * ask, Thin); drawCircle(ink, 10f, Offset(128f, 198f), alpha * ask * soft(0.38f, 0.44f, f)) } }
        else -> Unit
    }
}

/** Does it really come back? One photo leaves the phone, and comes back into its place. [p]: how far its step is. */
private fun DrawScope.sent(p: Float, breath: Float, pose: PhonePose, unit: Float, middle: Offset, c: FigureColours, icon: Painter) {
    val seen = soft(0.03f, 0.12f, p) * (1f - soft(0.9f, 0.98f, p))
    if (seen <= 0f) return
    val q = if (p * 2 > 1f) 2f - p * 2 else p * 2
    val out = soft(0f, 1f, q)
    val home = Piece.Photos.docked.center
    val at = Offset(mix(home.x, 14.2f, out), mix(home.y, 1.5f, out) - sin(out * PI.toFloat()) * 2.4f - 0.3f * breath)
    val depth = 3f * soft(0f, 0.3f, q)
    val grown = mix(0.8f, 1.1f, out)
    inPlane(pose, depth, unit, middle) {
        withTransform({ scale(grown, grown, at) }) {
            for (i in 1..4) drawRoundRect(Color.Black.copy(alpha = 0.07f * seen), at + Offset(-1.1f - 0.1f * i, -0.8f - 0.1f * i), Size(2.2f + 0.2f * i, 2.2f + 0.2f * i), CornerRadius(0.6f + 0.1f * i))
            drawRoundRect(c.accent, at - Offset(1.1f, 1.1f), Size(2.2f, 2.2f), CornerRadius(0.6f), alpha = seen)
        }
    }
    glyph(pose, depth, unit, middle, at, 1.3f, grown, icon, c.onAccent, seen)
}

/** The dock's icons in the parts that move: Phosphor Icons 2.1.1, light (MIT, licenses/Phosphor-MIT.txt), 256 units wide. */
private object DockShapes {
    private fun path(d: String) = PathParser().parsePathString(d).toPath()
    val key by lazy { path("M215.15,40.85A78,78,0,0,0,86.2,121.31l-56.1,56.1a13.94,13.94,0,0,0-4.1,9.9V216a14,14,0,0,0,14,14H72a6,6,0,0,0,6-6V206H96a6,6,0,0,0,6-6V182h18a6,6,0,0,0,4.24-1.76l10.45-10.44A77.59,77.59,0,0,0,160,174h.1A78,78,0,0,0,215.15,40.85ZM226,98.16c-1.12,35.16-30.67,63.8-65.88,63.84a65.93,65.93,0,0,1-24.51-4.67,6,6,0,0,0-6.64,1.26L117.51,170H96a6,6,0,0,0-6,6v18H72a6,6,0,0,0-6,6v18H40a2,2,0,0,1-2-2V187.31a2,2,0,0,1,.58-1.41l58.83-58.83a6,6,0,0,0,1.26-6.64A65.61,65.61,0,0,1,94,95.92C94,60.71,122.68,31.16,157.83,30A66,66,0,0,1,226,98.16ZM190,76a10,10,0,1,1-10-10A10,10,0,0,1,190,76Z") }
    val plane by lazy { path("M227.57,27.7a7,7,0,0,0-7.13-1.22L17.78,105.79a12.23,12.23,0,0,0,2.1,23.39L74,139.81V200a14,14,0,0,0,24.08,9.71l26.64-27.63,41.58,36.45a13.9,13.9,0,0,0,9.2,3.49,14.33,14.33,0,0,0,4.36-.69,13.86,13.86,0,0,0,9.34-10.17L229.82,34.57A7,7,0,0,0,227.57,27.7ZM22.05,117.37h0a.46.46,0,0,1,0-.32.51.51,0,0,1,.15-.08L181.91,54.45l-103.3,74L22.2,117.41Zm67.39,84A2,2,0,0,1,86,200V148.11l29.69,26Zm88.07,7.08a1.93,1.93,0,0,1-1.34,1.44,2,2,0,0,1-2-.4L89.64,135.34,215,45.5Z") }
    val bubble by lazy { path("M128,26A102,102,0,0,0,38.35,176.69L26.73,211.56a14,14,0,0,0,17.71,17.71l34.87-11.62A102,102,0,1,0,128,26Zm0,192a90,90,0,0,1-45.06-12.08,6.09,6.09,0,0,0-3-.81,6.2,6.2,0,0,0-1.9.31L40.65,217.88a2,2,0,0,1-2.53-2.53L50.58,178a6,6,0,0,0-.5-4.91A90,90,0,1,1,128,218Z") }
    val handset by lazy { path("M186.68,146.63l-32-16a6,6,0,0,0-6,.38L133,141.46A42.49,42.49,0,0,1,114.54,123L125,107.33a6,6,0,0,0,.38-6l-16-32A6,6,0,0,0,104,66a38,38,0,0,0-38,38,86.1,86.1,0,0,0,86,86,38,38,0,0,0,38-38A6,6,0,0,0,186.68,146.63ZM152,178a74.09,74.09,0,0,1-74-74,26,26,0,0,1,22.42-25.75l12.66,25.32-10.39,15.58a6,6,0,0,0-.54,5.63,54.43,54.43,0,0,0,29.07,29.07,6,6,0,0,0,5.63-.54l15.58-10.39,25.32,12.66A26,26,0,0,1,152,178Z") }
    val g by lazy { path("M222,128a94,94,0,1,1-21.49-59.82,6,6,0,1,1-9.25,7.64A82,82,0,1,0,209.78,134H128a6,6,0,0,1,0-12h88A6,6,0,0,1,222,128Z") }
    val shackle by lazy { path("M88 90V56a40 40 0 0 1 80 0V90") }
    val question by lazy { path("M92 96a36 36 0 1 1 54 31c-12 7-18 15-18 31") }
    val tick by lazy { path("M70 134 112 176 188 88") }

    /** [path] as far as [line] goes, 0 to 1. */
    fun part(path: Path, line: Float): Path = if (line >= 1f) path else Path().also { to ->
        PathMeasure().apply { setPath(path, false) }.let { it.getSegment(0f, it.length * line, to, true) }
    }
}
