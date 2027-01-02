package dev.nostafobic.qefto.design

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * 3.0.0 (N-455, the owner's pick): a button answers a tap twice. It sinks a little under the finger ([sinks]; buttons only, a small
 * exception to N-340 and N-350: cards and rows stay without it, and nothing overshoots, N-354), and its icon does what the button
 * does ([ActIcon]): an arrow goes up and comes back from below, a lid opens, a lock shuts, a check is written. Where its word or
 * icon changes, the new one takes the old one's place instead of being there from one frame to the next ([RollingWord]).
 *
 * The icons are the app's own drawables or Phosphor's. What moves on its own (a lid, a shackle, an arrow) is a part of the icon's
 * square ([IconActs.part]); everything else moves whole.
 */

/** What an icon does when its button is tapped. [ms]: how long that takes. */
internal enum class IconAct(val ms: Int) {
    /** Leaves at the top and comes back from below; the other way round; out at the top right, back from the bottom left. */
    Up(520), Down(520), Fly(520),
    /** Once round; the other way; a quarter, for a cross or a plus, which then looks the same again. */
    Turn(600), TurnBack(600), Quarter(360),
    Lid(550), Shackle(480), Key(500), Tilt(400), Pull(440),
    /** Is written from the left; lights up from below; appears from above. */
    Write(460), Wake(480), Scan(460),
    Blink(320), Press(320), Right(320), Left(320),
    /** Nothing it could act out: a small hop, so that every button answers the same way. */
    Hop(300),
}

internal object IconActs {
    private val acts = mapOf(
        R.drawable.ic_cloud_upload to IconAct.Up, R.drawable.ic_backup to IconAct.Up, R.drawable.ic_share to IconAct.Fly, R.drawable.ic_telegram to IconAct.Fly,
        R.drawable.ic_download to IconAct.Down, R.drawable.ic_reset to IconAct.TurnBack, R.drawable.ic_history to IconAct.TurnBack, R.drawable.ic_schedule to IconAct.Turn,
        R.drawable.ic_close to IconAct.Quarter, R.drawable.ic_add to IconAct.Quarter, R.drawable.ic_settings to IconAct.Turn,
        R.drawable.ic_trash to IconAct.Lid, R.drawable.ic_lock to IconAct.Shackle, R.drawable.ic_key to IconAct.Key, R.drawable.ic_star to IconAct.Tilt, R.drawable.ic_clean to IconAct.Tilt,
        R.drawable.ic_link to IconAct.Pull, R.drawable.ic_shield to IconAct.Write, R.drawable.ic_check to IconAct.Write,
        R.drawable.ic_hub to IconAct.Wake, R.drawable.ic_wifi to IconAct.Wake, R.drawable.ic_cast to IconAct.Wake, R.drawable.ic_fingerprint to IconAct.Scan, R.drawable.ic_scan to IconAct.Scan,
        R.drawable.ic_eye to IconAct.Blink, R.drawable.ic_stop to IconAct.Press, R.drawable.ic_pause to IconAct.Press,
        R.drawable.ic_play to IconAct.Right, R.drawable.ic_chevron to IconAct.Right, R.drawable.ic_chevron_back to IconAct.Left,
    )

    /** Phosphor's backup cloud has a check where Qefto's own has an arrow, and its chain's links lie in each other. */
    fun of(@DrawableRes icon: Int, style: IconStyle): IconAct = when {
        style != IconStyle.Qefto && icon == R.drawable.ic_backup -> IconAct.Write
        style != IconStyle.Qefto && icon == R.drawable.ic_link -> IconAct.Tilt
        else -> acts[icon] ?: IconAct.Hop
    }

    /** The part of [icon]'s square (24 units wide) that moves on its own in [style], in one or more pieces; empty where all of it does. */
    fun part(@DrawableRes icon: Int, style: IconStyle): List<Rect> {
        val own = style == IconStyle.Qefto
        return when (icon) {
            R.drawable.ic_download -> if (style == IconStyle.Fill) emptyList() else listOf(Rect(4.8f, 0f, 19.2f, 17f))
            // An arrow's head and its shaft; the cloud's two ends come close to the shaft.
            R.drawable.ic_backup -> if (own) listOf(Rect(8.1f, 10.4f, 15.9f, 16.2f), Rect(10.5f, 16.2f, 13.5f, 21.2f)) else listOf(Rect(10.4f, 9.6f, 18.8f, 16f))
            R.drawable.ic_cloud_upload -> if (style == IconStyle.Light) listOf(Rect(10.9f, 11f, 18.6f, 16f), Rect(13.2f, 16f, 15.3f, 21f)) else emptyList()
            R.drawable.ic_trash -> listOf(Rect(0f, 0f, 24f, if (own) 6.7f else 5.9f))
            R.drawable.ic_lock -> listOf(Rect(0f, 0f, 24f, if (own) 7.8f else if (style == IconStyle.Light) 7.45f else 7.3f))
            // The check on the shield: what's under it is written anew.
            R.drawable.ic_shield -> listOf(if (own) Rect(6f, 7f, 17.2f, 16f) else Rect(7.6f, 8.8f, 16.4f, 16f))
            else -> emptyList()
        }
    }
}

/** How far a button's icon is in what it does, 0 to 1; 1 at rest. */
@Stable
internal class IconGo(private val scope: CoroutineScope, private val reduced: Boolean) {
    internal val share = Animatable(1f)
    internal var act = IconAct.Hop

    /** The button was tapped. */
    fun go() {
        if (!reduced) scope.launch { share.snapTo(0f); share.animateTo(1f, tween(act.ms, easing = LinearEasing)) }
    }
}

@Composable
internal fun rememberIconGo(): IconGo {
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    return remember(scope, reduced) { IconGo(scope, reduced) }
}

/** A button's [icon]: it acts when [go] says so, and where another icon takes its place the one turns into the other. */
@Composable
internal fun ActIcon(@DrawableRes icon: Int, go: IconGo, size: Dp, tint: Color, modifier: Modifier = Modifier) {
    val style = LocalIconStyle.current
    val reduced = rememberReducedMotion()
    val change = remember { Change(icon) }
    if (change.now != icon) change.to(icon, !reduced)
    LaunchedEffect(icon) { change.run(ICON_CHANGE_MS) }
    val act = IconActs.of(icon, style)
    go.act = act
    val part = IconActs.part(icon, style)
    val painter = painterResource(PhosphorIcons.of(icon, style))
    val before = change.was?.let { painterResource(PhosphorIcons.of(it, style)) }
    Box(modifier.size(size).drawBehind {
        if (before != null) {
            val q = change.share
            turnedIcon(before, tint, 1f - q); turnedIcon(painter, tint, q)
        } else drawAct(painter, act, part, go.share.value, tint, style == IconStyle.Light)
    })
}

/** One of two icons that change places: [there] of the way here. */
private fun DrawScope.turnedIcon(painter: Painter, tint: Color, there: Float) {
    if (there <= 0f) return
    withTransform({ scale(0.5f + 0.5f * there, 0.5f + 0.5f * there); rotate(-30f * (1f - there)) }) { icon(painter, tint, there) }
}

private fun DrawScope.icon(painter: Painter, tint: Color, alpha: Float = 1f) = with(painter) { draw(size, alpha = alpha, colorFilter = ColorFilter.tint(tint)) }

/** [painter] as it is [p] of the way through [act]. [part]: what of it moves; [lines]: it's drawn in lines, so a part that isn't there yet is left out, not filled. */
internal fun DrawScope.drawAct(painter: Painter, act: IconAct, part: List<Rect>, p: Float, tint: Color, lines: Boolean) {
    if (p >= 1f) { icon(painter, tint); return }
    val unit = size.minDimension / 24f
    val zone = if (part.isEmpty()) null else Path().apply { part.forEach { addRect(Rect(it.left * unit, it.top * unit, it.right * unit, it.bottom * unit)) } }
    /** Out to [to] by [at], and home again. */
    fun there(at: Float) = if (p < at) ButtonEase.transform(p / at) else 1f - FastOutSlowInEasing.transform((p - at) / (1f - at))
    val round = FastOutSlowInEasing.transform(p)

    /** The moving part where [how] puts it, and the rest where it always is. */
    fun moved(alpha: Float = 1f, how: DrawTransform.() -> Unit) {
        if (zone == null) { withTransform(how) { icon(painter, tint, alpha) }; return }
        clipPath(zone, ClipOp.Difference) { icon(painter, tint) }
        withTransform(how) { clipPath(zone) { icon(painter, tint, alpha) } }
    }
    /** Away in the direction of [way], and back from the other side. */
    fun through(way: Offset) {
        val out = p < 0.45f
        val q = if (out) ButtonEase.transform(p / 0.45f) else ButtonEase.transform((p - 0.45f) / 0.55f)
        val at = way * (unit * 9f * (if (out) q else q - 1f))
        moved(if (out) 1f - q else q) { translate(at.x, at.y) }
    }
    when (act) {
        IconAct.Up -> through(Offset(0f, -1f))
        IconAct.Down -> through(Offset(0f, 1f))
        IconAct.Fly -> through(Offset(0.75f, -0.75f))
        IconAct.Turn -> moved { rotate(360f * round) }
        IconAct.TurnBack -> moved { rotate(-360f * round) }
        IconAct.Quarter -> moved { rotate(90f * round) }
        IconAct.Lid -> there(0.4f).let { q -> moved { translate(0f, -2.2f * unit * q); rotate(-18f * q, Offset(4f * unit, 6f * unit)) } }
        IconAct.Shackle -> (ButtonEase.transform((p / 0.25f).coerceAtMost(1f)) - FastOutSlowInEasing.transform(((p - 0.45f) / 0.4f).coerceIn(0f, 1f))).let { q -> moved { translate(0f, -3f * unit * q) } }
        IconAct.Key -> moved { rotate(-40f * there(0.45f)) }
        IconAct.Tilt -> moved { rotate(-14f * there(0.35f)) }
        IconAct.Pull -> {
            val apart = 2.4f * unit * there(0.4f)
            withTransform({ translate(-apart, 0f); clipRect(0f, 0f, size.width / 2, size.height) }) { icon(painter, tint) }
            withTransform({ translate(apart, 0f); clipRect(size.width / 2, 0f, size.width, size.height) }) { icon(painter, tint) }
        }
        IconAct.Write -> {
            val to = zone?.getBounds() ?: Rect(Offset.Zero, size)
            val x = to.left + to.width * FastOutSlowInEasing.transform((p * 1.15f - 0.15f).coerceIn(0f, 1f))
            // In a filled icon the check is a hole: what isn't written yet is covered.
            if (zone != null && !lines) { icon(painter, tint); drawRect(tint, Offset(x, to.top), Size(to.right - x, to.height)) }
            else { if (zone == null) icon(painter, tint, RESTS); clipRect(x, to.top, to.right, to.bottom, ClipOp.Difference) { icon(painter, tint) } }
        }
        // It never goes out: what the light hasn't reached yet stays, fainter.
        IconAct.Wake -> { icon(painter, tint, RESTS); clipRect(top = size.height * (1f - round)) { icon(painter, tint) } }
        IconAct.Scan -> { icon(painter, tint, RESTS); clipRect(bottom = size.height * round) { icon(painter, tint) } }
        IconAct.Blink -> moved { scale(1f, 1f - 0.85f * there(0.4f)) }
        IconAct.Press -> (1f - 0.2f * there(0.4f)).let { s -> moved { scale(s, s) } }
        IconAct.Right -> moved { translate(2.4f * unit * there(0.4f), 0f) }
        IconAct.Left -> moved { translate(-2.4f * unit * there(0.4f), 0f) }
        IconAct.Hop -> moved { translate(0f, -1.8f * unit * there(0.4f)) }
    }
}

/**
 * A button's word. Where it becomes another one (Start, then Pause) the new one comes up as the old one leaves, and the button
 * takes its width on the way. A number that only counts on changes at once.
 */
@Composable
internal fun RollingWord(text: String, style: TextStyle, color: Color) {
    val reduced = rememberReducedMotion()
    val change = remember { Change(text) }
    if (change.now != text) change.to(text, !reduced && letters(change.now) != letters(text))
    LaunchedEffect(text) { change.run(WORD_CHANGE_MS) }
    val before = change.was
    if (before == null) { QeftoText(text, style = style, color = color, maxLines = 1); return }
    Layout(content = {
        QeftoText(text, Modifier.graphicsLayer { alpha = change.share; translationY = size.height * 0.9f * (1f - change.share) }, style = style, color = color, maxLines = 1)
        QeftoText(before, Modifier.clearAndSetSemantics { }.graphicsLayer { alpha = 1f - change.share; translationY = -size.height * 0.9f * change.share }, style = style, color = color, maxLines = 1)
    }, modifier = Modifier.drawWithContent { clipRect(-2.dp.toPx(), 0f, size.width + 2.dp.toPx(), size.height) { this@drawWithContent.drawContent() } }) { (now, was), c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val a = now.measure(loose); val b = was.measure(loose)
        layout((b.width + (a.width - b.width) * change.share).roundToInt().coerceIn(c.minWidth, c.maxWidth), maxOf(a.height, b.height, c.minHeight)) { a.place(0, 0); b.place(0, 0) }
    }
}

/** A second line whose words can change while it's read (a size that's still counted): the new ones fade in over the old. */
@Composable
internal fun ChangingNote(text: String, modifier: Modifier = Modifier, color: Color = QeftoColors.Muted, style: TextStyle = Qefto.type.callout) {
    val reduced = rememberReducedMotion()
    val change = remember { Change(text) }
    if (change.now != text) change.to(text, !reduced)
    LaunchedEffect(text) { change.run(NOTE_CHANGE_MS) }
    val before = change.was
    if (before == null) { QeftoText(text, modifier, style = style, color = color); return }
    Layout(content = {
        QeftoText(text, Modifier.graphicsLayer { alpha = change.share }, style = style, color = color)
        QeftoText(before, Modifier.clearAndSetSemantics { }.graphicsLayer { alpha = 1f - change.share }, style = style, color = color)
    }, modifier = modifier) { (now, was), c ->
        val a = now.measure(c); val b = was.measure(c.copy(minWidth = 0, minHeight = 0))
        layout(a.width, a.height) { a.place(0, 0); b.place(0, 0) }
    }
}

/**
 * Words that are only known a moment after the page is there ([text] is null until then): their place is kept, as tall as [room]
 * takes, and they fade in once. Known from the start, they simply stand there.
 */
@Composable
fun ComingText(text: String?, room: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val seen = remember { Animatable(if (text == null) 0f else 1f) }
    val reduced = rememberReducedMotion()
    LaunchedEffect(text != null) { if (text != null && seen.value < 1f) seen.animateTo(1f, tween(if (reduced) 0 else NOTE_CHANGE_MS, easing = FastOutSlowInEasing)) }
    QeftoText(text ?: room, modifier.graphicsLayer { alpha = seen.value }.then(if (text == null) Modifier.clearAndSetSemantics { } else Modifier), style = style, color = color)
}

private fun letters(word: String) = word.filterNot { it.isDigit() }

/** What's shown [now], what it showed before while that's leaving, and how far that is. Each new picture of it starts at 0, never with a flash of the whole. */
internal class Change<T : Any>(now: T) {
    var now: T = now; private set
    var was by mutableStateOf<T?>(null); private set
    var share by mutableFloatStateOf(1f); private set

    fun to(next: T, moving: Boolean) { was = if (moving) now else null; share = if (moving) 0f else 1f; now = next }
    suspend fun run(ms: Int) { if (was == null) return; animate(0f, 1f, animationSpec = tween(ms, easing = ButtonEase)) { v, _ -> share = v }; was = null }
}

private const val RESTS = 0.3f
private const val ICON_CHANGE_MS = 240
private const val WORD_CHANGE_MS = 260
private const val NOTE_CHANGE_MS = 220

/** A button goes down a little under the finger and comes back, without overshooting. For buttons only. Before its surface, so that all of it goes. */
internal fun Modifier.sinks(press: ButtonPress): Modifier = graphicsLayer {
    val held = press.held.value
    if (held > 0f && !press.still) { translationY = SINK.toPx() * held; val s = 1f - SINK_SHARE * held; scaleX = s; scaleY = s }
}
internal val SINK = 1.dp
internal const val SINK_SHARE = 0.015f
