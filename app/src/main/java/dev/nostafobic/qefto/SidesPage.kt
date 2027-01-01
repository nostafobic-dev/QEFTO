package dev.nostafobic.qefto

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ChoiceRow
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoIcon
import dev.nostafobic.qefto.design.QeftoMark
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.qeftoClickable
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.QeftoPage
import dev.nostafobic.qefto.ui.shell.Side
import dev.nostafobic.qefto.ui.shell.SidePlaces

/**
 * Your sides (3.0.0, docs/v3/14-fifth-side.md): which four sides are on the front of the logo's pieces and which one is on a
 * back, opened from the button at the upper right of the open logo. A tap on a piece shows what's on both its faces.
 */
@Composable
internal fun SidesPage(places: SidePlaces, set: (SidePlaces) -> Unit, back: () -> Unit) {
    var piece by rememberSaveable { mutableIntStateOf(places.back.indexOfFirst { it != null }.coerceAtLeast(0)) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    QeftoPage {
        LargeTitle(tr("Your sides"), summary = tr("Four are in front. Another can be on a piece's back."), onBack = back)
        GlassPanel {
            SidesWheel(places, piece, { piece = it }, Modifier.align(Alignment.CenterHorizontally))
            QeftoText(tr("Tap a piece to change it"), Modifier.fillMaxWidth(), style = Qefto.type.callout, color = QeftoColors.Muted, textAlign = TextAlign.Center)
        }
        val front = places.front[piece]
        val behind = places.back[piece]
        GlassPanel {
            Row(Modifier.fillMaxWidth().qeftoClickable(label = tr("Which side is in front?"), shape = RoundedCornerShape(QeftoRadius.control)) { choosing = true },
                horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
                SideWell(front)
                SideWords(front.title, tr("In front"), Modifier.weight(1f))
                QeftoIcon(R.drawable.ic_chevron, null, size = 18.dp, tint = QeftoColors.Muted)
            }
            GlassDivider()
            if (behind != null) SideRow(behind, behind.title, tr("On the back"), tr("Turn it over"), R.drawable.ic_swap) { set(places.turnedOver(piece)) }
            // What's on another back can come to this one; with more sides than four, one of them always is.
            else places.back.filterNotNull().forEach { other ->
                SideRow(null, tr("Nothing on the back"), tr("{} is on the back of {}", other.title, places.front[places.back.indexOf(other)].title), tr("Put it here"), null) { set(places.behind(piece, other)) }
            }
        }
        if (places != SidePlaces.Default) GlassButton(tr("As it was at first"), { set(SidePlaces.Default); piece = SidePlaces.Default.back.indexOfFirst { it != null } },
            Modifier.fillMaxWidth(), icon = R.drawable.ic_reset, kind = ButtonKind.Quiet)
    }
    if (choosing) GlassDialog({ choosing = false }, tr("Which side is in front?")) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
            (places.front + places.back.filterNotNull()).forEach { side ->
                val here = side == places.front[piece]
                val on = places.back.indexOf(side)
                ChoiceRow(side.icon, side.title, if (here) tr("Here now") else if (on >= 0) tr("On the back of {}", places.front[on].title) else tr("In front. They change places"),
                    here, { set(places.inFront(piece, side)); choosing = false })
            }
        }
    }
}

@Composable
private fun SideWell(side: Side?) = Box(Modifier.size(40.dp).then(if (side == null) Modifier.border(1.dp, QeftoColors.Line, CircleShape) else Modifier.background(QeftoColors.Well, CircleShape)), contentAlignment = Alignment.Center) {
    if (side != null) QeftoIcon(side.icon, null, size = 20.dp, tint = QeftoColors.White)
}

@Composable
private fun SideWords(name: String, line: String, modifier: Modifier = Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
    QeftoText(name, style = Qefto.type.headline)
    Note(line)
}

@Composable
private fun SideRow(side: Side?, name: String, line: String, button: String, icon: Int?, act: () -> Unit) =
    dev.nostafobic.qefto.design.WordsAndButton(least = SIDE_WORDS, words = {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
            SideWell(side)
            SideWords(name, line, Modifier.weight(1f))
        }
    }) { GlassButton(button, act, icon = icon) }

/**
 * The logo as it opens, still and on a page: each piece with its icon and its names, the side behind just showing. [selected]
 * is in the theme's colour. The names run along the pieces' outer edges, as in the menu (SidesMenu.kt).
 */
@Composable
internal fun SidesWheel(places: SidePlaces, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val ink = Qefto.palette.ink
    val accent = Qefto.palette.accent
    BoxWithConstraints(modifier.widthIn(max = WHEEL).fillMaxWidth().aspectRatio(1f).selectableGroup(), contentAlignment = Alignment.Center) {
        // The mark takes the middle; the names stand in the room round it.
        val side = maxWidth * WHEEL_MARK
        fun at(k: Int): Offset = QeftoMark.centroids[QeftoMark.clockwise[k]].let { it + (it - Offset(50f, 50f)) * WHEEL_SPREAD }
        val fills = QeftoMark.clockwise.indices.map { k -> animateColorAsState(if (k == selected) accent else ink.copy(alpha = WHEEL_INK), tween(180), label = "Piece") }
        val behind = QeftoMark.clockwise.indices.map { k -> animateColorAsState(if (k == selected) accent.copy(alpha = 0.5f) else ink.copy(alpha = 0.26f), tween(180), label = "Behind") }
        Canvas(Modifier.fillMaxSize()) {
            val unit = side.toPx() / 100f
            val corner = Offset((size.width - side.toPx()) / 2f, (size.height - side.toPx()) / 2f)
            QeftoMark.clockwise.forEachIndexed { k, piece ->
                val away = (at(k) - QeftoMark.centroids[piece])
                fun outline(shift: Float) = android.graphics.Path(QeftoMark.paths[piece].asAndroidPath()).apply {
                    transform(android.graphics.Matrix().apply {
                        postTranslate(away.x + sideEdges[k].out.x * shift, away.y + sideEdges[k].out.y * shift)
                        postScale(unit, unit)
                        postTranslate(corner.x, corner.y)
                    })
                }.asComposePath()
                val face = outline(0f)
                if (places.back[k] != null) clipPath(face, ClipOp.Difference) { drawPath(outline(SIDES_BEHIND), behind[k].value) }
                drawPath(face, fills[k].value)
            }
        }
        QeftoMark.clockwise.indices.forEach { k ->
            val front = places.front[k]
            val back = places.back[k]
            // The whole piece takes the tap; TalkBack reads what's on both its faces.
            Box(Modifier.onWheel(side, at(k)).size(56.dp).qeftoClickable(role = Role.RadioButton, label = front.title, shape = CircleShape) { onSelect(k) }
                .semantics { this.selected = k == selected; contentDescription = if (back == null) front.title else tr("{}, with {} on its back", front.title, back.title) },
                contentAlignment = Alignment.Center) {
                QeftoIcon(front.icon, null, size = 22.dp, tint = if (k == selected) QeftoColors.OnAccent else QeftoColors.Background)
            }
            val edge = sideEdges[k]
            Column(Modifier.onWheel(side, edge.middle + (at(k) - QeftoMark.centroids[QeftoMark.clockwise[k]]), edge.out, if (back != null) SIDES_BEHIND else 0f)
                .graphicsLayer { rotationZ = edge.angle }.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                // The nearer name is the side in front: under the lower pieces that's the first line, over the upper ones the last.
                val names = listOf(front.title to true, back?.title to false).filter { it.first != null }
                (if (edge.out.y < 0f) names.reversed() else names).forEach { (name, first) ->
                    QeftoText(name!!, style = if (first) Qefto.type.label else Qefto.type.caption, color = if (first) QeftoColors.White else QeftoColors.Muted, maxLines = 1)
                }
            }
        }
    }
}

/** Places a part of the wheel with its middle at [at] (the mark's 100 units, a mark of [side] in the middle); with [out], beyond that point by its own half height, [gap] units and a little. */
private fun Modifier.onWheel(side: Dp, at: Offset, out: Offset? = null, gap: Float = 0f): Modifier = layout { measurable, c ->
    val part = measurable.measure(c.copy(minWidth = 0, minHeight = 0))
    layout(c.maxWidth, c.maxHeight) {
        val unit = side.toPx() / 100f
        val middle = Offset(c.maxWidth / 2f, c.maxHeight / 2f) + (at - Offset(50f, 50f)) * unit
        val stand = if (out == null) middle else middle + out * (part.height / 2f + gap * unit + 2.dp.toPx())
        part.place((stand.x - part.width / 2f).toInt(), (stand.y - part.height / 2f).toInt())
    }
}

/** How wide the wheel may be, the mark's share of it, how far its pieces part and how strong they are. */
private val WHEEL = 288.dp
private const val WHEEL_MARK = 0.66f
private const val WHEEL_SPREAD = 0.17f
private const val WHEEL_INK = 0.62f
/** The least room for a row's words before its button goes under them. */
private val SIDE_WORDS = androidx.compose.ui.unit.TextUnit(150f, androidx.compose.ui.unit.TextUnitType.Sp)
