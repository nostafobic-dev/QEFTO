package dev.nostafobic.qefto.phonecopy

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.design.LocalIconStyle
import dev.nostafobic.qefto.design.PhosphorIcons
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * 3.0.0 (docs/v3/02-switch-home.md): the phone in Switch, as an object: a body with a thickness, standing at an angle, its
 * screen made of six tiles that fill as far as each thing is safe, and a case that closes around it. Home, the checkup and
 * a restore draw it with other poses.
 */

/** What a phone is made of here, and where its tile is on the screen (in the figure's own units, see [PhonePose]). */
enum class Piece(val key: String, private val called: String, @param:DrawableRes val icon: Int, internal val at: Rect,
    /** Its place where the phone has a dock below the tiles: in the checkup (WalkFigure.kt). */ internal val docked: Rect) {
    Photos("photos", msg("Photos"), R.drawable.ic_image, tile(0, 1.8f, 7f), tile(0, 1.7f, 5.9f)),
    Contacts("contacts", msg("Contacts"), R.drawable.ic_people, tile(0, 9.2f, 5.2f), tile(0, 8f, 4.3f)),
    Calls("calls", msg("Calls"), R.drawable.ic_call, tile(0, 14.8f, 5.5f), tile(0, 12.7f, 4.6f)),
    Folders("folders", msg("Folders"), R.drawable.ic_folder, tile(1, 1.8f, 5.2f), tile(1, 1.7f, 4.3f)),
    Messages("messages", msg("Messages"), R.drawable.ic_chat, tile(1, 7.4f, 5.5f), tile(1, 6.4f, 4.6f)),
    Apps("apps", msg("Apps"), R.drawable.ic_apps, tile(1, 13.3f, 7f), tile(1, 11.4f, 5.9f));

    val title: String get() = tr(called)

    companion object {
        /** The words left of the phone and right of it, from the top. */
        val left = listOf(Photos, Contacts, Calls)
        val right = listOf(Folders, Messages, Apps)
    }
}

private fun tile(column: Int, top: Float, tall: Float) = Rect(Offset(if (column == 0) 0.94f else 5.8f, 0.44f + top), Size(4.46f, tall))

/** The body's size, its corners, half its depth in steps, how deep a step is, and how far away the eye is, all in the figure's units. */
internal const val BODY_W = 11.2f
internal const val BODY_H = 22.8f
private const val BODY_R = 2.4f
private const val STEPS = 11
private const val STEP = 0.11f
private const val EYE = 90f

/** How the phone stands: turned about its own three axes, in degrees, and how big a unit is (the body is 11.2 by 22.8 of them). */
@Immutable
class PhonePose(private val x: Float, private val y: Float, private val z: Float, val unit: Dp) {
    /** The same, in another size. */
    internal fun at(unit: Dp) = PhonePose(x, y, z, unit)

    // rotateX · rotateY · rotateZ, as the demo's CSS: a point is turned about Z first.
    private val m: FloatArray = run {
        val (cx, sx) = cosSin(x); val (cy, sy) = cosSin(y); val (cz, sz) = cosSin(z)
        floatArrayOf(
            cy * cz, -cy * sz, sy,
            sx * sy * cz + cx * sz, -sx * sy * sz + cx * cz, -sx * cy,
            -cx * sy * cz + sx * sz, cx * sy * sz + sx * cz, cx * cy,
        )
    }

    /** The nine values of an [android.graphics.Matrix] that puts what lies in the body's plane [depth] in front of it on screen: [unit] pixels a unit, the body's middle at [middle]. */
    internal fun plane(depth: Float, unit: Float, middle: Offset): FloatArray {
        val w0 = -m[6] / EYE; val w1 = -m[7] / EYE; val w2 = 1f - m[8] * depth / EYE
        fun row(a: Float, b: Float, c: Float, to: Float): FloatArray {
            // From the body's top left corner, scaled, and moved to its place.
            val tx = c - a * BODY_W / 2f - b * BODY_H / 2f
            val tw = w2 - w0 * BODY_W / 2f - w1 * BODY_H / 2f
            return floatArrayOf(a * unit + to * w0, b * unit + to * w1, tx * unit + to * tw)
        }
        return row(m[0], m[1], m[2] * depth, middle.x) + row(m[3], m[4], m[5] * depth, middle.y) + floatArrayOf(w0, w1, w2 - w0 * BODY_W / 2f - w1 * BODY_H / 2f)
    }

    /** Where [p] of the body's plane [depth] comes to lie. */
    internal fun on(p: Offset, depth: Float, unit: Float, middle: Offset): Offset {
        val a = plane(depth, unit, middle)
        val w = a[6] * p.x + a[7] * p.y + a[8]
        return Offset((a[0] * p.x + a[1] * p.y + a[2]) / w, (a[3] * p.x + a[4] * p.y + a[5]) / w)
    }

    /** The four corners of [piece]'s tile on screen, clockwise from its top left. */
    internal fun corners(piece: Piece, unit: Float, middle: Offset): List<Offset> =
        listOf(piece.at.topLeft, piece.at.topRight, piece.at.bottomRight, piece.at.bottomLeft).map { on(it, 0f, unit, middle) }

    /** The tile under [point], or null. */
    internal fun tileAt(point: Offset, unit: Float, middle: Offset): Piece? = Piece.entries.firstOrNull { piece ->
        val c = corners(piece, unit, middle)
        c.indices.all { i -> val a = c[i]; val b = c[(i + 1) % 4]; (b.x - a.x) * (point.y - a.y) - (b.y - a.y) * (point.x - a.x) >= 0f }
    }

    companion object {
        /** On Home, in the checkup, and the two of a restore: the old phone's copy on the left, the new phone on the right. */
        val Home = PhonePose(12f, -26f, 3f, 10.dp)
        val Work = PhonePose(10f, -20f, 2f, 13.dp)
        val Copy = PhonePose(12f, 28f, -3f, 8.8.dp)
        val New = PhonePose(12f, -28f, 3f, 10.dp)

        private fun cosSin(degrees: Float): Pair<Float, Float> = (degrees * PI.toFloat() / 180f).let { cos(it) to sin(it) }
    }
}

/** The room a figure takes: its body as it stands, with its depth and its shadow. */
internal fun PhonePose.room(): Pair<Dp, Dp> = unit * (BODY_W + 1.6f) to unit * (BODY_H + 1.4f)

/**
 * The phone. [full]: how much of each thing is safe, 0 to 1, read as it's drawn. [out]: left out on purpose. [rim]: how far its
 * case has closed, 0 to 1. [up]: the tiles being worked on stand out of it, as far as [lift] says. [ghost]: a copy of a phone,
 * not a phone. [onTile]: a tap on a tile; the words beside the phone say the same to TalkBack, so the figure itself is silent.
 */
@Composable
internal fun PhoneFigure(full: (Piece) -> Float, modifier: Modifier = Modifier, pose: PhonePose = PhonePose.Home, out: Set<Piece> = emptySet(),
    rim: () -> Float = { 0f }, up: Set<Piece> = emptySet(), lift: () -> Float = { 0f }, ghost: Boolean = false, onTile: ((Piece) -> Unit)? = null) {
    val p = Qefto.palette
    val icons = Piece.entries.associateWith { painterResource(PhosphorIcons.of(it.icon, LocalIconStyle.current)) }
    val (w, h) = pose.room()
    val colours = figureColours()
    val tap = androidx.compose.runtime.rememberUpdatedState(onTile)
    Canvas(modifier.size(w, h).then(if (onTile == null) Modifier else Modifier.pointerInput(pose) {
        detectTapGestures { at -> pose.tileAt(at, pose.unit.toPx(), figureMiddle(Size(size.width.toFloat(), size.height.toFloat()), pose.unit.toPx()))?.let { tap.value?.invoke(it) } }
    })) {
        val unit = pose.unit.toPx()
        val middle = figureMiddle(size, unit)
        if (!ghost) body(pose, unit, middle, colours) else ghostBody(pose, unit, middle, colours)
        for (piece in Piece.entries) if (piece !in up) tile(piece, pose, unit, middle, full(piece).coerceIn(0f, 1f), piece in out, ghost, colours, icons.getValue(piece), 0f)
        if (!ghost) {
            glass(pose, unit, middle)
            val closed = rim().coerceIn(0f, 1f)
            if (closed > 0f) inPlane(pose, 0.02f, unit, middle) { case(closed, colours.accent) }
        }
        for (piece in up) tile(piece, pose, unit, middle, full(piece).coerceIn(0f, 1f), piece in out, ghost, colours, icons.getValue(piece), lift().coerceIn(0f, 1f))
    }
}

@Composable
internal fun figureColours(): FigureColours { val p = Qefto.palette; return remember(p) { FigureColours(p.ink, p.background, p.accent, p.onAccent, p.caution, p.dark) } }

/** The body's middle in the figure's room: a little left and up, for the depth and the shadow. */
internal fun figureMiddle(size: Size, unit: Float) = Offset(size.width / 2f - 0.25f * unit, size.height / 2f - 0.35f * unit)

/** The figure's colours, from the theme's own. */
@Immutable
internal class FigureColours(val ink: Color, val background: Color, val accent: Color, val onAccent: Color, val caution: Color, val dark: Boolean) {
    /** The body's metal, between the text and the page, its darker and its lit side. */
    val metal = lerp(background, ink, 0.52f)
    val side = Brush.linearGradient(0f to lerp(metal, Color.Black, 0.38f), 0.46f to metal, 0.74f to lerp(metal, Color.White, 0.22f), 1f to lerp(metal, Color.Black, 0.3f), start = Offset.Zero, end = Offset(BODY_W, BODY_H * 0.4f))
    val edge = lerp(metal, Color.White, 0.2f)
    val key = lerp(metal, Color.Black, 0.28f)
    /** The screen: the theme's page, a little deeper. */
    val screen = if (dark) lerp(background, Color.Black, 0.18f) else lerp(background, ink, 0.08f)
    /** A tile with nothing in it, and its icon. */
    val empty = ink.copy(alpha = 0.09f)
    val line = ink.copy(alpha = 0.34f)
    val icon = lerp(background, ink, 0.74f)
    /** One that stands out of the phone is nearer to the light: brighter than the screen, by day too. */
    val raised = if (dark) lerp(background, ink, 0.26f) else lerp(background, Color.White, 0.7f)
    /** The light itself: of the words' colour by night, white by day. */
    val light = if (dark) ink.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.42f)
}

internal const val SCREEN = 0.44f
private val Glass = Color(0xFF0B0C0E)

/** Draws [draw] in the body's own units, lying in its plane [depth]. */
internal inline fun DrawScope.inPlane(pose: PhonePose, depth: Float, unit: Float, middle: Offset, draw: DrawScope.() -> Unit) {
    val canvas = drawContext.canvas
    canvas.save()
    canvas.nativeCanvas.concat(android.graphics.Matrix().apply { setValues(pose.plane(depth, unit, middle)) })
    draw()
    canvas.restore()
}

internal fun screen() = Path().apply { addRoundRect(RoundRect(SCREEN, SCREEN, BODY_W - SCREEN, BODY_H - SCREEN, CornerRadius(2f))) }

internal fun DrawScope.body(pose: PhonePose, unit: Float, middle: Offset, c: FigureColours) {
    // Its shadow on the card, under its foot.
    val foot = pose.on(Offset(BODY_W / 2f, BODY_H), -STEPS * STEP / 2f, unit, middle)
    val wide = Size(unit * BODY_W * 1.04f, unit * 2f)
    translate(foot.x - wide.width / 2f + unit * 0.5f, foot.y - wide.height * 0.62f) {
        drawOval(Brush.radialGradient(listOf(Color.Black.copy(alpha = if (c.dark) 0.5f else 0.28f), Color.Transparent), Offset(wide.width / 2f, wide.height / 2f), wide.width / 2f), Offset.Zero, wide)
    }
    for (n in STEPS downTo 1) inPlane(pose, -n * STEP, unit, middle) {
        drawRoundRect(c.side, Offset.Zero, Size(BODY_W, BODY_H), CornerRadius(BODY_R))
        // The keys on its right side.
        if (n in 3..6) { drawRoundRect(c.key, Offset(BODY_W - 0.34f, 4.6f), Size(0.5f, 3.2f), CornerRadius(0.2f)); drawRoundRect(c.key, Offset(BODY_W - 0.34f, 8.8f), Size(0.5f, 1.8f), CornerRadius(0.2f)) }
    }
    inPlane(pose, 0f, unit, middle) {
        drawRoundRect(Glass, Offset.Zero, Size(BODY_W, BODY_H), CornerRadius(BODY_R))
        drawRoundRect(c.edge, Offset(0.05f, 0.05f), Size(BODY_W - 0.1f, BODY_H - 0.1f), CornerRadius(BODY_R), style = Stroke(0.1f))
        drawRoundRect(c.screen, Offset(SCREEN, SCREEN), Size(BODY_W - 2 * SCREEN, BODY_H - 2 * SCREEN), CornerRadius(2f))
        drawCircle(Glass, 0.36f, Offset(BODY_W / 2f, 1.42f))
        drawCircle(Color(0xFF2B2F36), 0.29f, Offset(BODY_W / 2f, 1.42f), style = Stroke(0.14f))
        drawRoundRect(c.ink.copy(alpha = 0.55f), Offset(BODY_W / 2f - 1.7f, BODY_H - 1.2f), Size(3.4f, 0.26f), CornerRadius(0.13f))
    }
}

/** The glass catches the light across its upper left. */
internal fun DrawScope.glass(pose: PhonePose, unit: Float, middle: Offset) = inPlane(pose, 0.1f, unit, middle) {
    clipPath(screen()) { drawRoundRect(Brush.linearGradient(0f to Color(0x26FFFFFF), 0.27f to Color(0x12FFFFFF), 0.274f to Color.Transparent, start = Offset(0.4f, 0.4f), end = Offset(13f, 16f)),
        Offset(SCREEN, SCREEN), Size(BODY_W - 2 * SCREEN, BODY_H - 2 * SCREEN), CornerRadius(2f)) }
}

/** A copy of a phone: only its outlines, front and back. */
private fun DrawScope.ghostBody(pose: PhonePose, unit: Float, middle: Offset, c: FigureColours) {
    for ((depth, ink) in listOf(-STEPS * STEP to 0.34f, 0f to 0.66f)) inPlane(pose, depth, unit, middle) {
        drawRoundRect(c.ink.copy(alpha = ink), Offset(0.08f, 0.08f), Size(BODY_W - 0.16f, BODY_H - 0.16f), CornerRadius(BODY_R), style = Stroke(0.15f))
    }
}

/**
 * One tile: filled from below as far as [part] goes, in the theme's colour once it's all there; [solid]: how far it has turned
 * into that, 0 to 1. [lift] takes it out of the phone, [high] units above it and [grown] bigger.
 */
internal fun DrawScope.tile(piece: Piece, pose: PhonePose, unit: Float, middle: Offset, part: Float, out: Boolean, ghost: Boolean, c: FigureColours, icon: Painter, lift: Float,
    at: Rect = piece.at, solid: Float = if (part >= 1f) 1f else 0f, high: Float = 2.6f, grown: Float = 0.1f) {
    val round = CornerRadius(1f)
    val bigger = 1f + grown * lift
    inPlane(pose, high * lift, unit, middle) {
        val canvas = drawContext.canvas
        canvas.save()
        canvas.translate(at.center.x, at.center.y); canvas.scale(bigger, bigger); canvas.translate(-at.center.x, -at.center.y)
        if (lift > 0f) {
            for (i in 1..4) drawRoundRect(Color.Black.copy(alpha = 0.07f * lift), at.topLeft + Offset(-0.12f * i, 0.5f - 0.12f * i), Size(at.width + 0.24f * i, at.height + 0.24f * i), CornerRadius(1f + 0.12f * i))
            drawRoundRect(c.raised.copy(alpha = lift), at.topLeft, at.size, round)
        }
        when {
            out && solid <= 0f -> drawRoundRect(c.ink.copy(alpha = 0.4f), at.topLeft + Offset(0.08f, 0.08f), Size(at.width - 0.16f, at.height - 0.16f), round, style = Stroke(0.15f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.16f, 0.32f))))
            solid >= 1f -> drawRoundRect(if (ghost) c.accent.copy(alpha = 0.5f) else c.accent, at.topLeft, at.size, round)
            else -> {
                drawRoundRect(c.empty, at.topLeft, at.size, round)
                if (part > 0f) clipPath(Path().apply { addRoundRect(RoundRect(at, round)) }) {
                    drawRoundRect(c.accent.copy(alpha = 0.42f + 0.58f * solid), Offset(at.left, at.bottom - at.height * part), Size(at.width, at.height * part + 1f), CornerRadius(0.3f * (1f - solid)))
                }
                drawRoundRect(c.line.copy(alpha = c.line.alpha * (1f - solid)), at.topLeft + Offset(0.075f, 0.075f), Size(at.width - 0.15f, at.height - 0.15f), round, style = Stroke(0.15f))
            }
        }
        canvas.restore()
    }
    // The icon is drawn finer than the plane's units, which are as big as a tenth of it.
    val tint = lerp(c.icon, if (ghost) c.ink else c.onAccent, solid)
    glyph(pose, high * lift, unit, middle, at.center, 1.7f, bigger, icon, tint, if (out && solid < 1f) 0.5f else 1f)
}

/** [icon], [size] units big with its middle at [center], lying in the body's plane [depth]. */
internal fun DrawScope.glyph(pose: PhonePose, depth: Float, unit: Float, middle: Offset, center: Offset, size: Float, scale: Float, icon: Painter, tint: Color, alpha: Float) {
    val canvas = drawContext.canvas
    canvas.save()
    canvas.nativeCanvas.concat(android.graphics.Matrix().apply {
        postTranslate(-size * unit / 2f, -size * unit / 2f); postScale(1f / unit, 1f / unit); postScale(scale, scale); postTranslate(center.x, center.y)
        postConcat(android.graphics.Matrix().apply { setValues(pose.plane(depth, unit, middle)) })
    })
    with(icon) { draw(Size(size * unit, size * unit), alpha = alpha, colorFilter = ColorFilter.tint(tint)) }
    canvas.restore()
}

/** The case: a line round the front, from its upper left corner clockwise, [closed] of it there. */
internal fun DrawScope.case(closed: Float, colour: Color, wide: Float = 0.3f) {
    val l = -0.15f; val t = -0.25f; val r = BODY_W + 0.15f; val b = BODY_H + 0.25f; val c = 2.55f
    val whole = Path().apply {
        moveTo(l + c, t); lineTo(r - c, t); arcTo(Rect(r - 2 * c, t, r, t + 2 * c), -90f, 90f, false)
        lineTo(r, b - c); arcTo(Rect(r - 2 * c, b - 2 * c, r, b), 0f, 90f, false)
        lineTo(l + c, b); arcTo(Rect(l, b - 2 * c, l + 2 * c, b), 90f, 90f, false)
        lineTo(l, t + c); arcTo(Rect(l, t, l + 2 * c, t + 2 * c), 180f, 90f, false)
        close()
    }
    val part = if (closed >= 1f) whole else Path().also { to ->
        val measure = PathMeasure().apply { setPath(whole, false) }
        measure.getSegment(0f, measure.length * closed, to, true)
    }
    drawPath(part, colour, style = Stroke(wide))
}
