package dev.nostafobic.qefto

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoHaptics
import dev.nostafobic.qefto.design.QeftoIcon
import dev.nostafobic.qefto.design.QeftoMark
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.qeftoClickable
import dev.nostafobic.qefto.design.rememberReducedMotion
import dev.nostafobic.qefto.design.sideLight
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.ui.shell.Side
import dev.nostafobic.qefto.ui.shell.SidePlaces
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the top bar's logo and the sides menu share (beta22.1): whether the menu is wanted, whether any of it is on
 * screen (the logo hides meanwhile, so there's only ever one), where the logo is, and the finger that held the logo
 * while it's still down, so sliding onto a side and letting go picks it.
 */
@Stable
internal class SidesMenuState {
    var open by mutableStateOf(false)
    var visible by mutableStateOf(false)
        internal set
    /** N-456: the side that was picked is under the menu, its own logo with it: the growing piece is a window onto all of it. */
    var arrived by mutableStateOf(false)
        internal set
    /** While the menu has the logo, the page's own is hidden. */
    val hidden: Boolean get() = visible && !arrived
    var anchor by mutableStateOf<Rect?>(null)
    /** The finger that held the logo, in root coordinates, while it's still down. */
    var finger by mutableStateOf<Offset?>(null)
    /** Counts each time that finger lifts. */
    var lifted by mutableIntStateOf(0)
    fun lift(time: Long = 0L) { liftedAt = time; finger = null; lifted++ }
    /** 3.0.0: that finger's last places, for a flick, and when it lifted (the events' own times). */
    internal val track = FingerTrack()
    internal var liftedAt = 0L
        private set
    fun move(at: Offset, time: Long) { track.add(at, time); finger = at }
    /** rc11: how blurred the app behind the menu is, 0 to 1 ([sidesBlur]); read only while drawing. */
    var blur by mutableFloatStateOf(0f)
        internal set
    /**
     * rc11: the side being picked now is hidden under the grown piece, so the frame swaps to it at once instead of
     * turning the qefto ([dev.nostafobic.qefto.ui.shell.QeftoScaffold]'s instant turn).
     */
    var instant = false
        internal set
    /** rc11.1: the frame under the menu, recorded while the menu shows ([sidesFrame]), for the picture of the side being left. */
    internal var frame: androidx.compose.ui.graphics.layer.GraphicsLayer? = null
}

/**
 * rc11 (owner: "instead of theme preset background, use a blur background there, with increased blur effect"): the app
 * behind the sides menu blurred as the menu opens, [SIDES_BLUR] at its fullest. Only with live blur (Android 12+);
 * elsewhere the menu's own page-coloured backdrop hides the app as before.
 */
internal fun Modifier.sidesFrame(state: SidesMenuState, live: Boolean): Modifier = composed {
    val frame = androidx.compose.ui.graphics.rememberGraphicsLayer()
    state.frame = frame
    (if (!live) this else this.graphicsLayer {
        val amount = state.blur
        renderEffect = if (amount > 0.004f) SIDES_BLUR.toPx().let { r -> BlurEffect(r * amount, r * amount, TileMode.Clamp) } else null
    }).drawWithContent {
        // rc11.1: while the menu shows, the frame is drawn through a layer the menu can take a picture of when a side is
        // picked (the side being left, kept round the growing piece while the new side shows inside it).
        if (state.visible) {
            frame.record { this@drawWithContent.drawContent() }
            drawLayer(frame)
        } else drawContent()
    }
}

/**
 * N-359 (the owner after rc14: the menu "was a little bit faster before, now it feels slow and sloppy"): N-354 made
 * every spring critically damped but kept their stiffness, so the opening reached open at about 0.43 s instead of rc11's
 * 0.23 s. A critically damped spring is at 97 % when ω·t ≈ 5.35 (ω = √stiffness), so these are stiffer: open (the
 * tick) at about 0.24 s, folded home (the landing tick, 5 %) at about 0.19 s, still without overshoot. The lifts
 * and the grow after a pick have their own times since N-455 ([SIDES_LIT_STIFFNESS], [SIDES_GROW_MS]).
 */
internal const val SIDES_OPEN_STIFFNESS = 500f      // was 150
internal const val SIDES_FOLD_STIFFNESS = 600f      // was 210
/** A drag on the open menu let go of early: back open. */
internal const val SIDES_REOPEN_STIFFNESS = 500f    // was 220
/** The drag's pull towards the finger, sprung back to nothing. */
internal const val SIDES_PULL_STIFFNESS = 600f      // was 260 and 300
/** The whole logo leaning towards the finger. */
internal const val SIDES_LEAN_STIFFNESS = 400f      // was 260

/**
 * N-359/N-360 (the owner's recording of wrong side switches): holding the logo opens the menu with the finger still on
 * the logo. The menu's logo starts there, small, right under it, so the piece under the thumb was hovered at once; a
 * still finger sends no more moves, so it stayed hovered while the logo flew away, and letting go picked it: a side the
 * owner never chose, or the menu flashing shut when it was the current side. Now the holding finger hovers nothing
 * until the menu is open ([open], at the opening's tick) and has then slid more than the touch slop ([slop]) from where
 * it was at that moment: a deliberate slide. Only a piece hovered by that slide is picked on letting go; otherwise the
 * menu stays open for a tap or a slide.
 */
internal class ArmedSlide(private val slop: Float) {
    private var from: Offset? = null
    /** Whether the menu has come open since the finger went down. */
    var opened = false
        private set
    /** Whether the finger has slid on purpose since: only then does it hover and pick. */
    var armed = false
        private set

    fun reset() { from = null; opened = false; armed = false }

    /** The menu has just come open with the holding finger at [finger] (null: it's off the screen, or not known yet). */
    fun open(finger: Offset?) { opened = true; from = finger }

    /** The holding finger is at [finger]: true once it has slid on purpose, and from then on. */
    fun follow(finger: Offset): Boolean {
        if (armed) return true
        if (!opened) return false
        val start = from ?: finger.also { from = it }
        if ((finger - start).getDistance() > slop) armed = true
        return armed
    }
}

/** rc11: the sides menu's blur radius over the app (owner: "much more" than the notice card's 24 dp). */
internal val SIDES_BLUR = 64.dp

/**
 * rc11: how long the chosen piece takes to grow over the screen (rc11.1: with the new side's page inside it), and, with
 * Android's animations off, how long the menu takes to fade off the new side.
 */
internal const val SIDES_GROW_MS = 260
internal const val SIDES_REVEAL_MS = 210

/** How fast a piece lights up under the finger, and how fast the one it left goes dark: the light follows a quick finger (N-455), the rest stays calm. */
internal const val SIDES_LIT_STIFFNESS = 1680f
internal const val SIDES_UNLIT_STIFFNESS = 420f

/**
 * Each piece's outline as a region at 10× the glyph's 100-unit box, to tell exactly whether a finger is on a piece
 * (beta23.1: the nearest piece used to win from anywhere around the logo, so stray touches picked sides).
 */
private val pieceRegions: List<android.graphics.Region> by lazy {
    QeftoMark.paths.map { path ->
        val scaled = android.graphics.Path(path.asAndroidPath()).apply { transform(android.graphics.Matrix().apply { setScale(10f, 10f) }) }
        android.graphics.Region().apply { setPath(scaled, android.graphics.Region(0, 0, 1000, 1000)) }
    }
}

/** Whether [point] (100-unit box) is on piece [piece] or within [margin] units of it. */
private fun onPiece(piece: Int, point: Offset, margin: Float): Boolean {
    val region = pieceRegions[piece]
    if (region.contains((point.x * 10).toInt(), (point.y * 10).toInt())) return true
    if (margin <= 0f) return false
    for (i in 0 until 8) {
        val a = i * PI.toFloat() / 4f
        if (region.contains(((point.x + cos(a) * margin) * 10).toInt(), ((point.y + sin(a) * margin) * 10).toInt())) return true
    }
    return false
}

/**
 * rc11: how far each piece reaches from its centroid to its nearest edge, in the glyph's 100-unit box: the grow scales
 * a piece until even this, its narrowest reach, covers the screen.
 */
private val pieceReach: List<Float> by lazy {
    QeftoMark.paths.indices.map { piece ->
        val c = QeftoMark.centroids[piece]
        (0 until 48).minOf { i ->
            val a = i * 2f * PI.toFloat() / 48f
            var r = 0f
            while (r < 100f && pieceRegions[piece].contains(((c.x + cos(a) * r) * 10).toInt(), ((c.y + sin(a) * r) * 10).toInt())) r += 0.5f
            r.coerceAtLeast(2f)
        }
    }
}

/** rc11: each piece's box in the glyph's 100-unit space, for its sheen. */
private val pieceBounds: List<Rect> by lazy {
    QeftoMark.paths.map { path -> android.graphics.RectF().also { path.asAndroidPath().computeBounds(it, true) }.let { Rect(it.left, it.top, it.right, it.bottom) } }
}

private fun easeOutBack(t: Float): Float {
    val c1 = 1.55f; val c3 = c1 + 1f
    val x = t - 1f
    return 1f + c3 * x * x * x + c1 * x * x
}

/** The outer edge of a side's piece in the mark's 100 units, from its left end to its right: its middle, its slope, and out. */
internal class SideEdge(from: Offset, to: Offset, centroid: Offset) {
    val middle = (from + to) / 2f
    val angle = kotlin.math.atan2(to.y - from.y, to.x - from.x) * 180f / PI.toFloat()
    val out = Offset(to.y - from.y, from.x - to.x).let { it / it.getDistance() }.let { n ->
        val away = middle - centroid
        if (n.x * away.x + n.y * away.y < 0f) n * -1f else n
    }
}

/** The outer edges of Media, Hub, Cloud and Files ([QeftoMark.clockwise]). */
internal val sideEdges: List<SideEdge> = listOf(
    Offset(49.02f, 0.84f) to Offset(90.29f, 29.08f), Offset(66.99f, 89.68f) to Offset(93.97f, 52.33f),
    Offset(12.65f, 76.99f) to Offset(47.84f, 99.32f), Offset(6.41f, 50.77f) to Offset(30.14f, 8.71f),
).mapIndexed { k, (from, to) -> SideEdge(from, to, QeftoMark.centroids[QeftoMark.clockwise[k]]) }

/** How far a side's name stands from its piece's edge; its own padding adds 4 dp. */
private val SIDES_NAME_GAP = 2.dp

/**
 * QEFTO's sides as a live, touchable logo (beta22.1, the owner: "make the logo sides moving, real-time zooming in and
 * out, with interaction and motion graphics").
 *
 * - **Opening** (hold the logo): the glyph leaves the top bar on a swinging curve with a twirl and unfolds piece by
 *   piece, each twisting into place (N-354: settling without overshooting).
 * - **Choosing**: keep the finger down and, once the menu is open, slide onto a side (N-359: a deliberate slide, see
 *   [ArmedSlide]), or touch the open logo and slide: the piece under the finger lifts out and grows while the others
 *   make way, with a tick per piece; letting go on it picks it. A plain tap on a piece or its name picks it too. The
 *   grey mark travels to the chosen piece, ticking at each step.
 * - **Turning** (3.0.0, SidesTurn.kt): a piece can have one more side on its back ([places]). A finger resting on it makes it
 *   grow and lean; letting go then, or a flick outwards, turns it over and the side on its back opens. The words above the
 *   logo always say where letting go leads. Its second name, a swipe outwards in the open menu and TalkBack get there too.
 * - **While open**: the pieces drift gently, and the whole logo leans towards the finger.
 * - **Closing**: drag anywhere off the logo and it shrinks back towards the top bar under the finger, in real time;
 *   let go early and it springs open again, go far enough and it folds home. A tap outside or Back folds it home too.
 *
 * Animated values are read only while drawing and placing.
 */
@Composable
internal fun SidesMenu(state: SidesMenuState, current: Side, places: SidePlaces = SidePlaces.Default, arrange: (() -> Unit)? = null, pick: (Side) -> Unit) {
    val progress = remember { Animatable(0f) }
    val travel = remember { Animatable(0f) }
    val lifts = remember { List(4) { Animatable(0f) } }
    val lean = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val pull = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    // rc11 (owner: "the chosen piece will grow and the page will switch with the animation"): the chosen piece grows
    // over the screen ([grow], 0 → 1), the new side is put under it, then shows through as it fades ([reveal], 0 → 1).
    val grow = remember { Animatable(0f) }
    val reveal = remember { Animatable(0f) }
    var growing by remember { mutableStateOf<Int?>(null) }
    // rc11.1 (owner: the grow "shows a blank screen … instead, it should show the side's page"): once the new side is put
    // under the menu ([swapped]), the growing piece is a window onto it; round it, a picture of the side being left
    // ([leaving]), blurred, keeps the menu's look.
    var swapped by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    // rc11.1: the grow is over: nothing of the menu is drawn while it's put back (a frame of the logo folded home showed).
    var finishing by remember { mutableStateOf(false) }
    val leavingLayer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val reduced = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var from by remember { mutableIntStateOf(places.piece(current)) }
    var chosen by remember { mutableStateOf<Side?>(null) }
    var chosenPiece by remember { mutableStateOf<Int?>(null) }
    var hovered by remember { mutableStateOf<Int?>(null) }
    // 3.0.0: the finger is on a back's own name, or on the button to Your sides.
    var onBack by remember { mutableStateOf(false) }
    var onArrange by remember { mutableStateOf(false) }
    // The piece under a resting finger ([resting]) and how far it has grown, 0 to 1 ([rest]); [ready]: letting go turns it.
    val rest = remember { Animatable(0f) }
    var resting by remember { mutableStateOf<Int?>(null) }
    var ready by remember { mutableStateOf(false) }
    val restRun = remember { arrayOf<kotlinx.coroutines.Job?>(null) }
    val spot = remember { arrayOf<Offset?>(null) }
    // The piece a flick may have just left, and when.
    val left = remember { arrayOf<Pair<Int, Long>?>(null) }
    // The piece turning over ([turning]) and how far, in degrees.
    val flip = remember { Animatable(0f) }
    var turning by remember { mutableStateOf<Int?>(null) }
    val seenLift = remember { intArrayOf(state.lifted) }
    val slop = LocalViewConfiguration.current.touchSlop
    val slide = remember(slop) { ArmedSlide(slop) }

    LaunchedEffect(state.open) {
        if (state.open) {
            from = places.piece(current); chosen = null; chosenPiece = null; hovered = null; travel.snapTo(0f); pull.snapTo(Offset.Zero)
            restRun[0]?.cancel(); onBack = false; onArrange = false; ready = false; resting = null; turning = null; left[0] = null
            rest.snapTo(0f); flip.snapTo(0f)
            slide.reset()
            var locked = false
            progress.animateTo(1f, if (reduced) tween(0) else dev.nostafobic.qefto.design.fineSpring(dampingRatio = 1f, stiffness = SIDES_OPEN_STIFFNESS)) {
                // N-359: open: from here on the holding finger may slide onto a side.
                if (!locked && value > 0.97f) { locked = true; QeftoHaptics.tick(view); slide.open(state.finger) }
            }
            if (!slide.opened) slide.open(state.finger)
        } else {
            hovered = null; onBack = false; onArrange = false
            // rc11: a side picked with the grow is already on screen: nothing folds home.
            if (growing != null) return@LaunchedEffect
            // rc25 (N-296): closed and never opened (the app's first frame, behind the opening): nothing to fold, and
            // no landing tick (it buzzed under the opening's end).
            if (progress.value == 0f && pull.value == Offset.Zero) return@LaunchedEffect
            var home = false
            launch { pull.animateTo(Offset.Zero, spring(dampingRatio = 1f, stiffness = SIDES_PULL_STIFFNESS)) }
            progress.animateTo(0f, if (reduced) tween(0) else dev.nostafobic.qefto.design.fineSpring(dampingRatio = 1f, stiffness = SIDES_FOLD_STIFFNESS)) {
                if (!home && value < 0.05f) { home = true; QeftoHaptics.land(view) }
            }
        }
    }
    // The logo is given back in the same breath as the menu goes, or it blinked for a frame; a new hold takes it again.
    LaunchedEffect(Unit) { snapshotFlow { (state.open || progress.value > 0.002f || growing != null) to (state.open && !swapped) }.collect { (seen, anew) -> state.visible = seen; if (!seen || anew) state.arrived = false } }
    // rc11: the app behind blurs with the menu's opening, and is sharp again once the grown piece covers it.
    LaunchedEffect(Unit) {
        snapshotFlow {
            val open = progress.value.coerceIn(0f, 1f)
            when {
                growing == null -> open
                reduced -> open * (1f - reveal.value)
                // rc11.1: the new side is sharp under the menu; the side being left is the blurred picture round the piece.
                swapped -> 0f
                else -> open
            }
        }.collect { state.blur = it }
    }
    BackHandler(state.open) { state.open = false }
    val visible by remember { derivedStateOf { state.open || progress.value > 0.002f || growing != null } }
    if (!visible) return

    val ink = Qefto.palette.ink
    val background = QeftoColors.Background
    val accent = Qefto.palette.accent
    val onAccent = Qefto.palette.onAccent
    // rc11: frosted where the app behind is blurred live; the solid look stays elsewhere (Android 11, low RAM, live blur off).
    val frosted = Qefto.glass.quality == dev.nostafobic.qefto.design.GlassQuality.Backdrop
    val dark = Qefto.palette.dark
    val breath = if (reduced) null else rememberInfiniteTransition(label = "Sides drift")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(5200, easing = LinearEasing), RepeatMode.Restart), label = "Drift")
    var origin by remember { mutableStateOf(Offset.Zero) }

    val dens = androidx.compose.ui.platform.LocalDensity.current
    // 3.0.0: where the button to Your sides is, and each back's name: its size and how far out its middle stands.
    var arrangeAt by remember { mutableStateOf<Rect?>(null) }
    val backNames = remember { arrayOfNulls<androidx.compose.ui.unit.IntSize>(4) }
    val backNameOut = remember { FloatArray(4) }
    val frontNameHeight = remember { FloatArray(4) }

    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val big = minOf(w, h) * 0.62f
        val middle = Offset(w / 2f, h * 0.45f)
        val anchor = state.anchor
        val start = anchor?.center?.minus(origin) ?: Offset(w * 0.1f, h * 0.06f)
        val startSide = anchor?.width ?: (w * 0.08f)
        // The curve it swings along: down first, then across into the middle.
        val control = Offset(lerp(start.x, middle.x, 0.15f), lerp(start.y, middle.y, 1.05f))

        fun p() = progress.value
        fun side() = lerp(startSide, big, p())
        fun centre(): Offset {
            val t = p().coerceIn(0f, 1f)
            val u = 1f - t
            val onCurve = start * (u * u) + control * (2f * u * t) + middle * (t * t)
            // Past 1 (a spring's overshoot; none since N-354) it would keep going a touch beyond the middle, then come back.
            val beyond = (middle - control) * ((p() - 1f).coerceAtLeast(0f) * 0.3f)
            return onCurve + beyond + (lean.value + pull.value) * t
        }
        fun spin(): Float {
            val t = p().coerceIn(0f, 1f)
            return sin(PI.toFloat() * t) * -38f + lean.value.x / w * 18f
        }
        fun local(k: Int): Float = ((p() - k * 0.07f) / 0.79f).coerceIn(0f, 1f)
        fun spreadOf(k: Int): Float {
            val drift = breath?.value?.let { sin((it + k * 0.27f) * 2f * PI.toFloat()) * 0.014f * p().coerceIn(0f, 1f) } ?: 0f
            val pop = if (chosenPiece == k) 0.07f * travel.value else 0f
            return 0.17f * easeOutBack(local(k)) + 0.11f * lifts[k].value + drift + pop
        }
        fun twistOf(k: Int): Float = sin(PI.toFloat() * local(k)) * 30f * (if (k % 2 == 0) 1f else -1f)
        /** 3.0.0: how far piece [k] has grown under a resting finger, 0 to 1, and how far it leans or has turned. */
        fun restOf(k: Int): Float = if (k == resting || k == turning) rest.value else 0f
        fun angleOf(k: Int): Float = when (k) { turning -> flip.value; resting -> rest.value * SIDES_TILT; else -> 0f }
        fun swellOf(k: Int): Float = 1f + 0.14f * lifts[k].value + SIDES_REST_SWELL * restOf(k)
        /**
         * Where the middle of piece [k]'s outer edge is on screen, and which way is out from it, turning, twisting and
         * swelling with the piece (2.1.1, the owner's marked photo: the names stand along these edges).
         */
        fun edgeOf(k: Int): Pair<Offset, Offset> {
            val g = side(); val unit = g / 100f
            val centroid = QeftoMark.centroids[QeftoMark.clockwise[k]]
            val edge = sideEdges[k]
            val swell = swellOf(k)
            fun turned(o: Offset, degrees: Float): Offset {
                val a = degrees * PI.toFloat() / 180f
                return Offset(o.x * cos(a) - o.y * sin(a), o.x * sin(a) + o.y * cos(a))
            }
            val local = centroid + turned((edge.middle - centroid) * swell, twistOf(k)) + (centroid - Offset(50f, 50f)) * spreadOf(k)
            return centre() + turned((local - Offset(50f, 50f)) * unit, spin()) to turned(edge.out, spin() + twistOf(k))
        }
        fun light(): Float = chosenPiece?.let { from + Math.floorMod(it - from, 4) * travel.value } ?: from.toFloat()
        /** Where piece [k]'s centre is on screen, with all of the above. */
        fun pieceCentre(k: Int): Offset {
            val g = side(); val unit = g / 100f
            val centroid = QeftoMark.centroids[QeftoMark.clockwise[k]]
            val at = centre() - Offset(g / 2f, g / 2f) + (centroid + (centroid - Offset(50f, 50f)) * spreadOf(k)) * unit
            val a = spin() * PI.toFloat() / 180f
            val d = at - centre()
            return centre() + Offset(d.x * cos(a) - d.y * sin(a), d.x * sin(a) + d.y * cos(a))
        }
        /** Whether [at] (overlay coordinates) is over the logo at all, gaps included. */
        fun overLogo(at: Offset): Boolean = (at - centre()).getDistance() < side() * 0.62f
        /**
         * The piece under [at], or null (beta23.1): only on the piece itself, give or take a few units, a little more for
         * the piece already lifted so it doesn't flicker at its edge, and more again for one that's ready to turn: it leans, so
         * its edge isn't where the finger feels it. Gaps and the space around pick nothing.
         */
        fun pieceAt(at: Offset): Int? {
            if (!overLogo(at)) return null
            val g = side(); val unit = g / 100f
            val c = centre()
            val a = -spin() * PI.toFloat() / 180f
            val d = at - c
            val upright = c + Offset(d.x * cos(a) - d.y * sin(a), d.x * sin(a) + d.y * cos(a))
            val corner = c - Offset(g / 2f, g / 2f)
            val order = QeftoMark.clockwise.indices.sortedByDescending { if (it == hovered) 1 else 0 }
            for (k in order) {
                val piece = QeftoMark.clockwise[k]
                val centroid = QeftoMark.centroids[piece]
                val away = (centroid - Offset(50f, 50f)) * spreadOf(k)
                var local = (upright - corner) / unit - away
                val grow = swellOf(k)
                local = centroid + (local - centroid) / grow
                val t = -twistOf(k) * PI.toFloat() / 180f
                val q = local - centroid
                local = centroid + Offset(q.x * cos(t) - q.y * sin(t), q.x * sin(t) + q.y * cos(t))
                if (onPiece(piece, local, if (k != hovered) 2.5f else if (ready) 10f else 6f)) return k
            }
            return null
        }
        /** Where a back's own name stands ([at]), or null: a finger that slides onto it needn't rest. */
        fun backNameAt(at: Offset): Int? = QeftoMark.clockwise.indices.firstOrNull { k ->
            val room = backNames[k] ?: return@firstOrNull false
            val (edge, out) = edgeOf(k)
            val d = at - (edge + out * backNameOut[k])
            val a = -(sideEdges[k].angle + spin()) * PI.toFloat() / 180f
            abs(d.x * cos(a) - d.y * sin(a)) <= room.width / 2f && abs(d.x * sin(a) + d.y * cos(a)) <= room.height / 2f
        }
        /** Between a piece that's ready and its second name, where its first one stands: that's still the piece. */
        fun beforeName(at: Offset): Int? {
            val k = hovered?.takeIf { ready } ?: return null
            val room = backNames[k] ?: return null
            val (edge, out) = edgeOf(k)
            val d = at - edge
            return k.takeIf { d.x * out.x + d.y * out.y in 0f..backNameOut[k] && abs(d.y * out.x - d.x * out.y) <= room.width / 2f }
        }
        /** The rest under the finger is over: the piece goes back to its size. */
        fun still() {
            restRun[0]?.cancel(); restRun[0] = null; spot[0] = null; ready = false
            if (rest.value > 0f && turning == null) scope.launch { rest.animateTo(0f, tween(180)) }
        }
        fun startRest(k: Int, at: Offset) {
            spot[0] = at
            restRun[0] = scope.launch {
                kotlinx.coroutines.delay(SIDES_REST_MS.toLong())
                resting = k
                rest.animateTo(1f, tween(if (reduced) 0 else SIDES_READY_MS - SIDES_REST_MS, easing = FastOutSlowInEasing))
                ready = true
                QeftoHaptics.threshold(view)
            }
        }
        fun hover(k: Int?, back: Boolean = false, button: Boolean = false) {
            if (k == hovered && back == onBack && button == onArrange) return
            val other = k != hovered
            // A piece that's ready stays so until the finger leaves it, also on the way over its second name (N-455).
            if (other || !ready) still()
            hovered = k; onBack = back; onArrange = button
            if (k != null || button) QeftoHaptics.tick(view)
            if (other) lifts.forEachIndexed { i, a -> scope.launch { a.animateTo(if (i == k) 1f else 0f, spring(dampingRatio = 1f, stiffness = if (i == k) SIDES_LIT_STIFFNESS else SIDES_UNLIT_STIFFNESS)) } }
        }
        /** The finger is at [at] (at [time]): what it's on lifts, and a piece with a back grows while it rests there. */
        fun over(at: Offset, time: Long) {
            val button = arrange != null && arrangeAt?.contains(at) == true
            val named = if (button) null else backNameAt(at)
            val k = named ?: if (button) null else pieceAt(at) ?: beforeName(at)
            val was = hovered
            if (k != was || (named != null) != onBack || button != onArrange) {
                if (was != null && k != was && !onBack && places.back[was] != null && rest.value > 0f) left[0] = was to time
                hover(k, named != null, button)
                if (k != null && named == null && places.back[k] != null && !ready) startRest(k, at)
                return
            }
            val from = spot[0] ?: return
            if (!ready && k != null && (at - from).getDistance() > with(dens) { (if (rest.value > 0f) SIDES_TREMBLE_GROWN else SIDES_TREMBLE).toPx() }) { still(); startRest(k, at) }
        }
        fun leanTo(at: Offset?) {
            val target = if (at == null) Offset.Zero else ((at - centre()) * 0.05f).let { o ->
                val max = big * 0.06f
                if (o.getDistance() > max) o * (max / o.getDistance()) else o
            }
            scope.launch { lean.animateTo(target, spring(dampingRatio = 1f, stiffness = SIDES_LEAN_STIFFNESS)) }
        }
        /** rc11: piece [k] grows into [side]'s page (reduced motion: the menu fades off the new side). */
        suspend fun growInto(k: Int, side: Side) {
            growing = k
            // rc11.1: a picture of the side being left (only where it's shown blurred), then the new side goes under
            // the menu at once, and the piece grows over the screen with the new side's page inside it.
            if (!reduced && frosted) leaving = runCatching { state.frame?.toImageBitmap() }.getOrNull()
            state.instant = true
            pick(side)
            swapped = true; state.arrived = true
            if (!reduced) grow.animateTo(1f, tween(SIDES_GROW_MS, easing = SidesGrowEasing))
            QeftoHaptics.land(view)
            if (reduced) reveal.animateTo(1f, tween(SIDES_REVEAL_MS, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            finishing = true
            state.open = false
            progress.snapTo(0f); pull.snapTo(Offset.Zero); lean.snapTo(Offset.Zero)
            lifts.forEach { it.snapTo(0f) }
            grow.snapTo(0f); reveal.snapTo(0f); rest.snapTo(0f); flip.snapTo(0f)
            hovered = null; onBack = false; chosen = null; chosenPiece = null; resting = null; turning = null; ready = false
            state.instant = false
            swapped = false; leaving = null
            growing = null
            finishing = false
        }
        fun choose(k: Int) {
            if (chosen != null || !state.open) return
            val side = places.front[k]
            restRun[0]?.cancel(); ready = false
            chosen = side; chosenPiece = k
            QeftoHaptics.select(view)
            leanTo(null)
            if (side != current) scope.launch { growInto(k, side) }
            else scope.launch {
                val steps = Math.floorMod(k - from, 4)
                if (steps > 0 && !reduced) {
                    var passed = 0
                    travel.animateTo(1f, tween(110 * steps + 90, easing = FastOutSlowInEasing)) {
                        val at = (value * steps + 0.08f).toInt()
                        if (at > passed) { passed = at; QeftoHaptics.tick(view) }
                    }
                } else travel.snapTo(1f)
                hover(null)
                pick(side)
                state.open = false
            }
        }
        /** 3.0.0: piece [k] turns over, and the side on its back opens by itself. */
        fun turn(k: Int) {
            if (chosen != null || !state.open) return
            val side = places.back[k] ?: return choose(k)
            restRun[0]?.cancel(); ready = false
            chosen = side; chosenPiece = k
            QeftoHaptics.select(view)
            leanTo(null)
            hovered = k; onBack = true; onArrange = false
            scope.launch {
                lifts.forEachIndexed { i, a -> launch { a.animateTo(if (i == k) 1f else 0f, spring(dampingRatio = 1f, stiffness = if (i == k) SIDES_LIT_STIFFNESS else SIDES_UNLIT_STIFFNESS)) } }
                if (!reduced) {
                    val grown = if (resting == k) rest.value else 0f.also { rest.snapTo(0f) }
                    flip.snapTo(grown * SIDES_TILT)
                    turning = k
                    launch { rest.animateTo(1f, tween(200, easing = FastOutSlowInEasing)) }
                    flip.animateTo(180f, tween(SIDES_TURN_MS, easing = SidesTurnEasing))
                    kotlinx.coroutines.delay(SIDES_TURN_LOOK_MS.toLong())
                }
                if (side != current) growInto(k, side) else { pick(side); state.open = false }
            }
        }
        /** The finger lets go at [time] after [track]: where it is opens, or the piece it rested on turns. */
        fun letGo(track: FingerTrack, time: Long) {
            val k = hovered
            val gone = left[0]?.takeIf { time - it.second < SIDES_LEFT_MS }
            left[0] = null
            fun flicked(piece: Int) = places.back[piece] != null && track.flicked(edgeOf(piece).second, time, dens.density)
            when {
                onArrange -> { hover(null); state.open = false; arrange?.invoke() }
                k != null && (onBack || ready || rest.value > 0f && flicked(k)) -> turn(k)
                k == null && gone != null && flicked(gone.first) -> turn(gone.first)
                k != null -> choose(k)
                else -> leanTo(null)
            }
        }

        // The finger that held the logo: once the menu is open, slide onto a side and let go to pick it (N-359: not
        // before, and not without a deliberate slide; see ArmedSlide).
        LaunchedEffect(Unit) {
            snapshotFlow { state.finger }.collect { f ->
                if (f == null || chosen != null) return@collect
                if (!slide.follow(f)) return@collect
                val at = f - origin
                over(at, state.track.last); leanTo(at)
            }
        }
        LaunchedEffect(state.lifted) {
            if (state.lifted == seenLift[0]) return@LaunchedEffect
            seenLift[0] = state.lifted
            val slid = slide.armed
            slide.reset()
            if (slid) letGo(state.track, state.liftedAt) else leanTo(null)
            state.track.clear()
        }

        /** rc11: how far the grow has gone, 0 → 1. */
        fun g() = if (growing == null) 0f else grow.value
        /** Where piece [k]'s 100-unit place is on screen, twisting, swelling ([extra] more) and turning with the logo. */
        fun onScreen(k: Int, extra: Float = 1f): android.graphics.Matrix {
            val gl = side(); val unit = gl / 100f
            val c = centre(); val corner = c - Offset(gl / 2f, gl / 2f)
            val centroid = QeftoMark.centroids[QeftoMark.clockwise[k]]
            val away = (centroid - Offset(50f, 50f)) * spreadOf(k)
            val swell = swellOf(k) * (1f + if (chosenPiece == k) 0.06f * travel.value else 0f) * extra
            return android.graphics.Matrix().apply {
                postScale(swell, swell, centroid.x, centroid.y)
                postRotate(twistOf(k), centroid.x, centroid.y)
                postScale(unit, unit)
                postTranslate(corner.x + away.x * unit, corner.y + away.y * unit)
                postRotate(spin(), c.x, c.y)
            }
        }
        /**
         * rc11.1: the growing piece's outline on screen, once the new side is under it: it grows from where it is until
         * even its narrowest part covers the screen, moving to the middle as it goes. Null when nothing grows.
         */
        fun window(w: Float, h: Float): androidx.compose.ui.graphics.Path? {
            val big = growing ?: return null
            if (reduced || !swapped) return null
            val grown = grow.value
            val piece = QeftoMark.clockwise[big]
            val at = pieceCentre(big)
            val reachPx = pieceReach[piece] * (side() / 100f) * swellOf(big)
            val needed = (kotlin.math.hypot(w / 2f, h / 2f) * 1.06f / reachPx).coerceAtLeast(1f)
            val s = kotlin.math.exp(kotlin.math.ln(needed) * grown)
            val move = (Offset(w / 2f, h / 2f) - at) * grown
            val m = onScreen(big).apply {
                postScale(s, s, at.x, at.y)
                postTranslate(move.x, move.y)
            }
            return android.graphics.Path(QeftoMark.paths[piece].asAndroidPath()).apply { transform(m) }.asComposePath()
        }
        /** 3.0.0: one face of piece [k] on screen, turned by [degrees] about its outer edge, [depth] in front of its middle, [shift] units further out. */
        fun face(k: Int, degrees: Float, depth: Float, shift: Float, extra: Float): androidx.compose.ui.graphics.Path {
            val piece = QeftoMark.clockwise[k]
            val m = android.graphics.Matrix().apply { setValues(turnMatrix(sideEdges[k].out, QeftoMark.centroids[piece], degrees, depth)) }
            if (shift != 0f) m.postTranslate(sideEdges[k].out.x * shift, sideEdges[k].out.y * shift)
            m.postConcat(onScreen(k, extra))
            return android.graphics.Path(QeftoMark.paths[piece].asAndroidPath()).apply { transform(m) }.asComposePath()
        }
        /** rc11: what's left of the menu's words and icons while the piece grows over them. */
        fun words() = if (finishing) 0f else (1f - g() * 3f).coerceIn(0f, 1f) * (if (growing != null && reduced) 1f - reveal.value else 1f)

        // Backdrop: blooms in with the logo; touches here drive the logo. rc11: over the blurred app, a shade (dark
        // themes) or a light veil (light themes) instead of the page colour, so the app shows through, blurred.
        val shade = if (!frosted) background else if (dark) Color.Black.copy(alpha = SIDES_SHADE_DARK) else Color.White.copy(alpha = SIDES_VEIL_LIGHT)
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = (p() * 1.4f).coerceIn(0f, 1f) * (if (growing != null && reduced) 1f - reveal.value else 1f)
        }.drawBehind {
            if (finishing) return@drawBehind
            val hole = window(size.width, size.height)
            if (hole == null) { drawRect(shade); return@drawBehind }
            // rc11.1: everything but the growing piece: the side being left, blurred and shaded as the menu showed it
            // (or the page colour where there's no picture of it); inside the piece, the new side's page.
            clipPath(hole, androidx.compose.ui.graphics.ClipOp.Difference) {
                val picture = leaving
                if (picture != null) {
                    val r = SIDES_BLUR.toPx() * p().coerceIn(0f, 1f)
                    leavingLayer.renderEffect = if (r > 0.5f) BlurEffect(r, r, TileMode.Clamp) else null
                    leavingLayer.record { drawImage(picture, topLeft = -origin) }
                    drawLayer(leavingLayer)
                    drawRect(shade)
                } else drawRect(background)
            }
        }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (chosen != null || !state.open) return@awaitEachGesture
                    // On the logo (gaps included) a finger hovers and picks; elsewhere it closes or zooms back.
                    val onLogo = overLogo(down.position)
                    var total = Offset.Zero
                    var moved = false
                    val track = FingerTrack().apply { add(down.position, down.uptimeMillis) }
                    if (onLogo) { over(down.position, down.uptimeMillis); leanTo(down.position) }
                    val pressed = hovered.takeIf { onLogo && !onBack }
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            when {
                                onLogo -> letGo(track, change.uptimeMillis)
                                !moved -> state.open = false
                                // Let go of the real-time zoom: far enough folds it home, otherwise it springs open.
                                progress.value < 0.72f -> state.open = false
                                else -> scope.launch {
                                    launch { pull.animateTo(Offset.Zero, spring(dampingRatio = 1f, stiffness = SIDES_PULL_STIFFNESS)) }
                                    progress.animateTo(1f, dev.nostafobic.qefto.design.fineSpring(dampingRatio = 1f, stiffness = SIDES_REOPEN_STIFFNESS))
                                }
                            }
                            break
                        }
                        total += change.position - change.previousPosition
                        if (total.getDistance() > viewConfiguration.touchSlop) moved = true
                        track.add(change.position, change.uptimeMillis)
                        // 3.0.0: a quick swipe outwards on a piece with a back turns it at once.
                        if (pressed != null && places.back[pressed] != null &&
                            swipedOut(total, change.uptimeMillis - down.uptimeMillis, edgeOf(pressed).second, SIDES_SWIPE.toPx())) { turn(pressed); change.consume(); break }
                        if (onLogo) { over(change.position, change.uptimeMillis); leanTo(change.position) }
                        else if (moved) {
                            val p = (1f - total.getDistance() / (big * 1.25f)).coerceIn(0.05f, 1f)
                            scope.launch { progress.snapTo(p); pull.snapTo(total * 0.35f) }
                        }
                        change.consume()
                    }
                }
            })

        // 3.0.0: the icons of a piece with a back are drawn with it, so they turn with it.
        val frontIcons = QeftoMark.clockwise.indices.map { k -> places.back[k]?.let { sideIcon(places.front[k]) } }
        val backIcons = QeftoMark.clockwise.indices.map { k -> places.back[k]?.let { sideIcon(it) } }
        // The logo itself, drawn piece by piece.
        Canvas(Modifier.fillMaxSize()) {
            if (finishing) return@Canvas
            val g = side()
            val unit = g / 100f
            val c = centre()
            val corner = c - Offset(g / 2f, g / 2f)
            val lit = light()
            val anyLift = lifts.maxOf { it.value }
            val grown = g()
            val big = growing
            /** How dim piece [k] is beside a lifted one, and its strength on the frosted menu or a plain page; 3.0.0: full in the theme's colour once it's the one under the finger. */
            fun strength(k: Int): Float {
                val lift = lifts[k].value
                val dim = 1f - 0.3f * (anyLift - lift).coerceAtLeast(0f)
                val light = sideLight(lit, k)
                val still = if (frosted) SIDES_PIECE - (SIDES_PIECE - SIDES_CURRENT) * light else 1f - 0.58f * light
                return lerp(still * dim, 1f, lift)
            }
            fun piece(k: Int, extra: Float, fade: Float) {
                val piece = QeftoMark.clockwise[k]
                val centroid = QeftoMark.centroids[piece]
                val away = (centroid - Offset(50f, 50f)) * spreadOf(k)
                val swell = (swellOf(k) + (if (chosenPiece == k) 0.06f * travel.value else 0f)) * extra
                val fill = androidx.compose.ui.graphics.lerp(ink, accent, lifts[k].value)
                withTransform({
                    translate(corner.x + away.x * unit, corner.y + away.y * unit)
                    scale(unit, unit, pivot = Offset.Zero)
                    rotate(twistOf(k), pivot = centroid)
                    scale(swell, swell, pivot = centroid)
                }) {
                    val path = QeftoMark.paths[piece]
                    if (!frosted) drawPath(path, fill, alpha = strength(k) * fade)
                    else glassPiece(path, pieceBounds[piece], fill, dark, strength(k) * fade, SIDES_RIM.toPx() / (unit * swell), fade)
                }
            }
            /**
             * 3.0.0: a piece with one more side on its back: a plate with a thickness, and behind it the other side, just
             * showing past its outer edge. It leans and turns over as one, its icon on each face.
             */
            fun plate(k: Int, extra: Float, fade: Float) {
                if (fade <= 0f) return
                val angle = angleOf(k)
                val seen = if (showsBack(angle)) angle - 180f else angle
                val lift = lifts[k].value
                val front = face(k, seen, SIDES_THICK, 0f, extra)
                val fill = androidx.compose.ui.graphics.lerp(ink, accent, lift)
                val rim = androidx.compose.ui.graphics.lerp(ink, androidx.compose.ui.graphics.lerp(accent, Color.Black, 0.38f), lift)
                clipPath(front, androidx.compose.ui.graphics.ClipOp.Difference) {
                    // Gone as it turns: then it's this side that comes.
                    val behind = if (turning == k) (1f - (angle - SIDES_TILT) / 26f).coerceIn(0f, 1f) else 1f
                    if (behind > 0f) drawPath(face(k, 0f, 0f, SIDES_BEHIND + SIDES_BEHIND_READY * restOf(k), extra), fill, alpha = lerp(SIDES_BEHIND_INK, SIDES_BEHIND_LIT, lift) * fade * behind)
                    if (seen != 0f) for (depth in listOf(0f, -SIDES_THICK)) drawPath(face(k, seen, depth, 0f, extra), rim, alpha = strength(k) * fade)
                }
                val box = front.getBounds()
                if (!frosted) drawPath(front, fill, alpha = strength(k) * fade) else glassPiece(front, box, fill, dark, strength(k) * fade, SIDES_RIM.toPx(), fade)
                val shown = ((local(k) - 0.45f) / 0.4f).coerceIn(0f, 1f) * words()
                if (shown <= 0f) return
                val centroid = QeftoMark.centroids[QeftoMark.clockwise[k]]
                val m = android.graphics.Matrix().apply {
                    val px = SIDES_ICON.toPx() * SIDES_ICON_FINE
                    postTranslate(-px / 2f, -px / 2f)
                    val fit = (0.4f + 0.6f * easeOutBack(((local(k) - 0.45f) / 0.4f).coerceIn(0f, 1f))) / (unit * SIDES_ICON_FINE)
                    postScale(fit, fit)
                    postTranslate(centroid.x, centroid.y)
                    postConcat(android.graphics.Matrix().apply { setValues(turnMatrix(sideEdges[k].out, centroid, seen, SIDES_THICK)) })
                    postConcat(onScreen(k, extra))
                }
                val tint = androidx.compose.ui.graphics.lerp(background, onAccent, lift)
                val painter = if (showsBack(angle)) backIcons[k] else frontIcons[k]
                drawContext.canvas.let { canvas ->
                    canvas.save()
                    canvas.nativeCanvas.concat(m)
                    val px = SIDES_ICON.toPx() * SIDES_ICON_FINE
                    if (painter != null) with(painter) { draw(androidx.compose.ui.geometry.Size(px, px), alpha = shown * fade, colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint)) }
                    canvas.restore()
                }
            }
            // The lifted piece last, over its neighbours: one that's ready to turn is big enough to reach them.
            fun pieces() = QeftoMark.clockwise.indices.sortedBy { lifts[it].value }.forEach { k ->
                if (k == big && !reduced) return@forEach
                // rc11: the others shrink and fade as the chosen piece grows.
                val smaller = 1f - 0.35f * grown
                val fade = (1f - grown * 1.8f).coerceIn(0f, 1f) * (if (big != null && reduced) 1f - reveal.value else 1f)
                if (places.back[k] != null) plate(k, smaller, fade) else rotate(spin(), pivot = c) { piece(k, smaller, fade) }
            }
            // Nothing of the others over the page that's growing in.
            val opening = window(size.width, size.height)
            if (opening == null) pieces() else clipPath(opening, androidx.compose.ui.graphics.ClipOp.Difference) { pieces() }
            // rc11.1: the growing piece is a window onto the new side; its glass edge fades as it covers the screen.
            opening?.let { hole ->
                val edge = (1f - grown * 1.4f).coerceIn(0f, 1f)
                if (edge > 0f) drawPath(hole, if (frosted) Color.White.copy(alpha = 0.55f * edge) else ink.copy(alpha = 0.5f * edge),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(SIDES_RIM.toPx() * 1.5f))
            }
        }

        QeftoMark.clockwise.indices.forEach { k ->
            val target = places.front[k]
            val behind = places.back[k]
            // The side's icon, cut out of its piece; it pops in as the piece unfolds and grows with it when lifted.
            if (behind == null) QeftoIcon(target.icon, null, size = SIDES_ICON, tint = androidx.compose.ui.graphics.ColorProducer { androidx.compose.ui.graphics.lerp(background, onAccent, lifts[k].value) },
                modifier = Modifier.layout { measurable, constraints ->
                val icon = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(icon.width, icon.height) {
                    val at = pieceCentre(k)
                    icon.place((at.x - icon.width / 2f).toInt(), (at.y - icon.height / 2f).toInt())
                }
            }.graphicsLayer {
                val shown = ((local(k) - 0.45f) / 0.4f).coerceIn(0f, 1f)
                alpha = shown * words()
                val s = (0.4f + 0.6f * easeOutBack(shown)) * (1f + 0.18f * lifts[k].value)
                scaleX = s; scaleY = s
                rotationZ = spin() + twistOf(k)
            })
            // Its name along the piece's outer edge, just off it, sliding out from the piece (2.1.1, the owner's marked
            // photo; it stood level, further out). It turns with the piece.
            QeftoText(target.title, style = Qefto.type.label,
                // rc11: on the frosted menu every name is in the ink (owner's example), over the shade.
                color = if (frosted || target == (chosen ?: current) || hovered == k) QeftoColors.White else QeftoColors.Muted,
                modifier = Modifier.layout { measurable, constraints ->
                    val label = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    layout(label.width, label.height) {
                        val shown = ((local(k) - 0.55f) / 0.4f).coerceIn(0f, 1f)
                        val (edge, out) = edgeOf(k)
                        frontNameHeight[k] = label.height.toFloat()
                        val at = edge + out * (label.height / 2f + SIDES_NAME_GAP.toPx() * easeOutBack(shown) + SIDES_NAME_MOVES.toPx() * restOf(k))
                        label.place((at.x - label.width / 2f).toInt(), (at.y - label.height / 2f).toInt())
                    }
                }.graphicsLayer {
                    // 3.0.0: it steps back once letting go leads to the side behind.
                    alpha = ((local(k) - 0.55f) / 0.4f).coerceIn(0f, 1f) * words() * (if (hovered == k && (ready || onBack)) 0.45f else 1f)
                    rotationZ = sideEdges[k].angle + spin() + twistOf(k)
                }
                    .qeftoClickable(label = "${target.title}: ${target.tagline}", shape = RoundedCornerShape(QeftoRadius.chip)) { choose(k) }
                    .padding(horizontal = QeftoSpace.s, vertical = QeftoSpace.xs)
                    .semantics { contentDescription = if (target == current) tr("{}, current side", target.title) else target.title })
        }
        // 3.0.0: the side on a piece's back has its name under the first, a little smaller; a tap on it, or a finger that
        // slides onto it, turns the piece. TalkBack reads it as a side of its own.
        QeftoMark.clockwise.indices.forEach { k ->
            val target = places.back[k] ?: return@forEach
            val lead = hovered == k && (ready || onBack)
            QeftoText(target.title, style = if (lead) Qefto.type.label else Qefto.type.caption,
                color = if (lead) QeftoColors.White else if (frosted) ink.copy(alpha = SIDES_SECOND) else QeftoColors.Muted,
                modifier = Modifier.layout { measurable, constraints ->
                    val label = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    backNames[k] = androidx.compose.ui.unit.IntSize(label.width, label.height)
                    layout(label.width, label.height) {
                        val shown = ((local(k) - 0.55f) / 0.4f).coerceIn(0f, 1f)
                        val (edge, out) = edgeOf(k)
                        backNameOut[k] = frontNameHeight[k] + label.height / 2f - QeftoSpace.s.toPx() + SIDES_NAME_GAP.toPx() * easeOutBack(shown) + SIDES_NAME_MOVES.toPx() * restOf(k)
                        val at = edge + out * backNameOut[k]
                        label.place((at.x - label.width / 2f).toInt(), (at.y - label.height / 2f).toInt())
                    }
                }.graphicsLayer {
                    alpha = ((local(k) - 0.55f) / 0.4f).coerceIn(0f, 1f) * words()
                    rotationZ = sideEdges[k].angle + spin() + twistOf(k)
                }
                    .qeftoClickable(label = "${target.title}: ${target.tagline}", shape = RoundedCornerShape(QeftoRadius.chip)) { turn(k) }
                    .padding(horizontal = QeftoSpace.s, vertical = QeftoSpace.xs)
                    .semantics { contentDescription = if (target == current) tr("{}, current side", target.title) else tr("{}, on the back of {}", target.title, places.front[k].title) })
        }

        // 3.0.0: what letting go would do now, above the logo, where no hand covers it (the hint under the logo said only
        // how to pick). Beside the logo where there's no room above it (a phone on its side).
        val insets = dev.nostafobic.qefto.design.steadyStatusBars.asPaddingValues()
        Column(Modifier.layout { measurable, constraints ->
            val side = QeftoSpace.l.roundToPx()
            val top = insets.calculateTopPadding().toPx() + QeftoSpace.s.toPx()
            val above = middle.y - big * 0.56f - SIDES_NAMES_ROOM.toPx()
            val beside = w > h
            val wide = if (beside) (middle.x - big * 0.62f - SIDES_NAMES_ROOM.toPx()).toInt() - side * 2 else constraints.maxWidth - side * 2
            val words = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = wide.coerceAtLeast(0)))
            layout(constraints.maxWidth, constraints.maxHeight) {
                if (beside) words.place(side + (wide - words.width) / 2, (middle.y - words.height / 2f).toInt())
                else words.place((w / 2f - words.width / 2f).toInt(), (above - words.height).coerceAtLeast(top).toInt())
            }
        }.graphicsLayer { alpha = ((p() - 0.6f) / 0.4f).coerceIn(0f, 1f) * words() }
            .semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
            val (said, leads) = when {
                onArrange -> tr("Your sides") to tr("Choose which four are in front")
                chosen != null -> chosen!!.title to (chosenPiece?.takeIf { places.back[it] == chosen }?.let { tr("On the back of {}", places.front[it].title) } ?: chosen!!.tagline)
                hovered == null -> tr("Choose a side") to tr("Slide to one, or tap it")
                else -> {
                    val front = places.front[hovered!!]; val back = places.back[hovered!!]
                    when {
                        back == null -> front.title to tr("Let go to open it")
                        onBack -> back.title to tr("On the back of {}", front.title)
                        ready -> back.title to tr("Let go to turn it over")
                        else -> front.title to tr("Keep holding for {}", back.title)
                    }
                }
            }
            QeftoText(said, style = Qefto.type.largeTitle, maxLines = 1)
            QeftoText(leads, style = Qefto.type.callout, color = if (frosted) ink.copy(alpha = SIDES_SECOND) else QeftoColors.Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        if (arrange != null) Box(Modifier.align(androidx.compose.ui.Alignment.TopEnd).windowInsetsPadding(dev.nostafobic.qefto.design.steadyStatusBars)
            .padding(horizontal = QeftoSpace.l, vertical = QeftoSpace.s).graphicsLayer { alpha = ((p() - 0.6f) / 0.4f).coerceIn(0f, 1f) * words() }
            .onGloballyPositioned { c -> val at = c.positionInRoot() - origin; arrangeAt = Rect(at, androidx.compose.ui.geometry.Size(c.size.width.toFloat(), c.size.height.toFloat())) }
            .then(if (onArrange) Modifier.background(accent, androidx.compose.foundation.shape.CircleShape) else Modifier)) {
            dev.nostafobic.qefto.design.GlassIconButton(dev.nostafobic.qefto.R.drawable.ic_settings, tr("Your sides"), { state.open = false; arrange() }, tint = if (onArrange) onAccent else QeftoColors.White)
        }
    }
}

/** 3.0.0: [side]'s icon to draw on a face of its piece. */
@Composable
private fun sideIcon(side: Side): androidx.compose.ui.graphics.painter.Painter =
    androidx.compose.ui.res.painterResource(dev.nostafobic.qefto.design.PhosphorIcons.of(side.icon, dev.nostafobic.qefto.design.LocalIconStyle.current))

/**
 * rc11: a frosted piece of the menu (owner's example): the ink as light glass over the blurred app ([fill] its opacity),
 * a soft sheen from its top and a hairline of light round its edge ([rim] wide in the path's units), [fade] taking the
 * sheen and rim away. Drawn in the glyph's 100-unit space.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.glassPiece(path: androidx.compose.ui.graphics.Path, box: Rect, ink: Color, dark: Boolean,
    fill: Float, rim: Float, fade: Float) {
    if (fill > 0f) drawPath(path, ink, alpha = fill)
    if (fade <= 0f) return
    val shine = if (dark) Color.White else Color.White
    drawPath(path, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(shine.copy(alpha = (if (dark) 0.22f else 0.16f) * fade), Color.Transparent),
        box.top, box.bottom))
    clipPath(path) {
        drawPath(path, androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(shine.copy(alpha = (if (dark) 0.55f else 0.4f) * fade), shine.copy(alpha = (if (dark) 0.12f else 0.1f) * fade)), box.top, box.bottom),
            style = androidx.compose.ui.graphics.drawscope.Stroke(rim * 2f))
    }
}

/** rc11: the grow's pace: it gathers speed, then slows as it covers the screen. */
/** rc11: the grow's curve (2.1.0 rc3 list part 6: the theme grow's too, ThemeGrow.kt). */
internal val SidesGrowEasing = androidx.compose.animation.core.CubicBezierEasing(0.45f, 0f, 0.2f, 1f)

/** rc11, measured on the owner's example: the pieces' glass (light grey over the darkened blur), the current side's darker. */
internal const val SIDES_PIECE = 0.56f
internal const val SIDES_CURRENT = 0.21f
internal val SIDES_RIM = 1.dp
/** rc11: the shade over the blurred app in dark themes, and the light veil in light themes. */
internal const val SIDES_SHADE_DARK = 0.42f
internal const val SIDES_VEIL_LIGHT = 0.46f

/** 3.0.0: an icon's size on a piece, and how much finer it's drawn (a grown piece shows it bigger). */
private val SIDES_ICON = 26.dp
private const val SIDES_ICON_FINE = 1.5f
/** How strong the side behind a piece shows past its edge, at rest and once its piece is the one under the finger. */
private const val SIDES_BEHIND_INK = 0.3f
private const val SIDES_BEHIND_LIT = 0.5f
/** The second names' and the words' ink over the frosted menu. */
internal const val SIDES_SECOND = 0.8f
/** How far the names move out with a piece that grows, and the room they take above the logo. */
private val SIDES_NAME_MOVES = 10.dp
private val SIDES_NAMES_ROOM = 44.dp
/** A flick may leave its piece before it's over: it still counts for this long, in ms. */
private const val SIDES_LEFT_MS = 160L
