package dev.nostafobic.qefto.phonecopy

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.design.LocalIconStyle
import dev.nostafobic.qefto.design.PhosphorIcons
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.rememberReducedMotion
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** One thing on its way from the copy to the phone. [n]: which of its kind, [high] and [side]: its own arc. */
private class Flyer(val piece: Piece, val n: Int, val born: Long, val high: Float, val side: Float)

private const val FLIGHT_MS = 1_050L
/** How often one leaves; an app's icon is bigger, so it has more room. */
private const val OFTEN_MS = 220L
private const val OFTEN_APPS_MS = 340L
private val Arc = CubicBezierEasing(0.45f, 0.05f, 0.35f, 1f)

/**
 * The two phones of a restore (docs/v3/06-restore.md › What you see): the copy on the left, which stays whole, because it does,
 * and this phone on the right, filling up. While something really comes over ([moving]), its things fly from the one to the
 * other, each into its tile. [faces]: first letters of the contacts, [apps]: the apps' own pictures.
 */
@Composable
internal fun Flight(copy: Set<Piece>, full: (Piece) -> Float, now: Piece?, moving: Boolean, rim: () -> Float, oldName: String, newName: String, modifier: Modifier = Modifier,
    out: Set<Piece> = emptySet(), faces: List<String> = emptyList(), apps: List<ImageBitmap> = emptyList()) {
    val reduced = rememberReducedMotion()
    val style = LocalIconStyle.current
    val icons = listOf(R.drawable.ic_image, R.drawable.ic_call_in, R.drawable.ic_call_out, R.drawable.ic_call_missed, R.drawable.ic_chat, R.drawable.ic_folder, R.drawable.ic_apps).map { painterResource(PhosphorIcons.of(it, style)) }
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val letter = Qefto.type.label.copy(color = Qefto.palette.background)
    val letters = remember(faces, letter) { faces.distinct().take(26).associateWith { measurer.measure(it, letter) } }
    val ink = Qefto.palette.ink; val page = Qefto.palette.background
    val flyers = remember { ArrayList<Flyer>() }
    // Read only while drawing: the page isn't composed again for it.
    val clock = remember { mutableLongStateOf(0L) }
    val leaves by rememberUpdatedState(moving)
    val lift = remember { Animatable(0f) }
    LaunchedEffect(now) { if (reduced) lift.snapTo(1f) else { lift.snapTo(0f); lift.animateTo(1f, tween(360, easing = FastOutSlowInEasing)) } }
    LaunchedEffect(now, moving, reduced) {
        if (reduced || now == null || !moving) { while (flyers.isNotEmpty()) withFrameMillis { t -> flyers.removeAll { t - it.born > FLIGHT_MS }; clock.longValue = t }; return@LaunchedEffect }
        var next = 0L; var n = 0
        while (true) withFrameMillis { t ->
            if (leaves && t >= next) { flyers += Flyer(now, n++, t, 34f + Random.nextFloat() * 26f, (Random.nextFloat() - 0.5f) * 10f); next = t + if (now == Piece.Apps) OFTEN_APPS_MS else OFTEN_MS }
            flyers.removeAll { t - it.born > FLIGHT_MS }
            clock.longValue = t
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Smaller on a narrow screen, so both stand side by side.
        val by = if (maxWidth < 290.dp) 0.84f else 1f
        val left = PhonePose.Copy.let { it.at(it.unit * by) }; val right = PhonePose.New.let { it.at(it.unit * by) }
        var box by remember { mutableStateOf<LayoutCoordinates?>(null) }
        var from by remember { mutableStateOf(Offset.Zero) }; var to by remember { mutableStateOf(Offset.Zero) }
        Row(Modifier.fillMaxWidth().padding(top = 36.dp).onGloballyPositioned { box = it }.clearAndSetSemantics {}, Arrangement.SpaceEvenly, Alignment.Bottom) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(QeftoSpace.m)) {
                PhoneFigure({ if (it in copy) 1f else 0f }, Modifier.onGloballyPositioned { from = it.positionInRoot() }, pose = left, ghost = true)
                Caption(oldName)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(QeftoSpace.m)) {
                PhoneFigure(full, Modifier.onGloballyPositioned { to = it.positionInRoot() }, pose = right, out = out, rim = rim, up = listOfNotNull(now).toSet(), lift = { lift.value })
                Caption(newName)
            }
        }
        val size = 28.dp
        Canvas(Modifier.matchParentSize()) {
            val t = clock.longValue
            val zero = box?.takeIf { it.isAttached }?.positionInRoot() ?: return@Canvas
            // The row stands 36 dp below the canvas' own top.
            val shift = Offset(0f, 36.dp.toPx()) - zero
            for (f in flyers) {
                val a = middle(left, f.piece) + from + shift; val b = middle(right, f.piece) + to + shift
                val p = ((t - f.born).toFloat() / FLIGHT_MS).coerceIn(0f, 1f)
                fly(f, Arc.transform(p), a, b, size.toPx(), art(f, icons, letters, apps, ink, page))
            }
        }
    }
}

@Composable
private fun Caption(name: String) = QeftoText(name, Modifier.padding(horizontal = QeftoSpace.xs).graphicsLayer {}, style = Qefto.type.callout, color = QeftoColors.Muted, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)

/** Where [piece]'s tile has its middle, in the figure's own room. */
private fun DrawScope.middle(pose: PhonePose, piece: Piece): Offset {
    val unit = pose.unit.toPx()
    val (w, h) = pose.room()
    val c = pose.corners(piece, unit, figureMiddle(Size(w.toPx(), h.toPx()), unit))
    return Offset(c.sumOf { it.x.toDouble() }.toFloat() / 4f, c.sumOf { it.y.toDouble() }.toFloat() / 4f)
}

/** [t]: how far along its arc, 0 to 1. It grows as it leaves and shrinks into its tile. */
private fun DrawScope.fly(f: Flyer, t: Float, a: Offset, b: Offset, size: Float, draw: DrawScope.(Float) -> Unit) {
    val u = 1f - t
    val high = min(a.y, b.y) - f.high.dp.toPx()
    val x = a.x + (b.x - a.x) * t + f.side.dp.toPx() * sin(PI.toFloat() * t)
    val y = u * u * a.y + 2f * u * t * (2f * high - (a.y + b.y) / 2f) + t * t * b.y
    val s = when { t < 0.2f -> 0.5f + t * 2.5f; t > 0.75f -> 1f - (t - 0.75f) * 1.8f; else -> 1f }
    val seen = when { t < 0.1f -> t * 10f; t > 0.94f -> (1f - t) / 0.06f; else -> 1f }.coerceIn(0f, 1f)
    translate(x - size / 2f, y - size / 2f) { scale(s, s, Offset(size / 2f, size / 2f)) { draw(seen) } }
}

private fun DrawScope.art(f: Flyer, icons: List<Painter>, letters: Map<String, TextLayoutResult>, apps: List<ImageBitmap>, ink: androidx.compose.ui.graphics.Color, page: androidx.compose.ui.graphics.Color): DrawScope.(Float) -> Unit = { seen ->
    val size = 28.dp.toPx()
    fun sign(painter: Painter, round: Float) {
        drawRoundRect(ink, Offset.Zero, Size(size, size), CornerRadius(round), alpha = seen)
        val s = 16.dp.toPx()
        translate((size - s) / 2f, (size - s) / 2f) { with(painter) { draw(Size(s, s), alpha = seen, colorFilter = ColorFilter.tint(page)) } }
    }
    val soft = 8.dp.toPx(); val round = size / 2f
    when (f.piece) {
        Piece.Photos -> sign(icons[0], soft)
        Piece.Contacts -> letters.values.elementAtOrNull(if (letters.isEmpty()) 0 else f.n % letters.size).let { l ->
            drawCircle(ink, size / 2f, Offset(size / 2f, size / 2f), alpha = seen)
            if (l != null) drawText(l, topLeft = Offset((size - l.size.width) / 2f, (size - l.size.height) / 2f), alpha = seen)
        }
        Piece.Calls -> sign(icons[1 + listOf(0, 1, 0, 2)[f.n % 4]], round)
        Piece.Apps -> if (apps.isEmpty()) sign(icons[6], soft) else apps[f.n % apps.size].let { drawImage(it, IntOffset.Zero, IntSize(it.width, it.height), IntOffset.Zero, IntSize(size.toInt(), size.toInt()), alpha = seen) }
        Piece.Messages -> sign(icons[4], 12.dp.toPx())
        Piece.Folders -> sign(icons[5], soft)
    }
}
