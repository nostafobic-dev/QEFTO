package dev.nostafobic.qefto.phonecopy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.markerClickable
import dev.nostafobic.qefto.design.marked
import dev.nostafobic.qefto.design.rememberMarker
import kotlin.math.abs

/** What stands beside the phone for one [Piece]: how far its tile is filled, its mark and a word or a number. */
@Immutable
data class PieceSays(val full: Float, val mark: Mark, val words: String)

/**
 * The phone between its six words, a line from each to its tile (docs/v3/02-switch-home.md). A tap on a word or on its tile
 * opens what's behind it ([open]). Where the words don't fit beside the phone (large text, a narrow phone) they stand under
 * it, two by two, without lines: nothing is cut.
 */
@Composable
internal fun PhoneAround(says: Map<Piece, PieceSays>, modifier: Modifier = Modifier, pose: PhonePose = PhonePose.Home, rim: () -> Float = { 0f },
    full: (Piece) -> Float = { says[it]?.full ?: 0f }, ghost: Boolean = false, open: ((Piece) -> Unit)? = null) =
    // A smaller phone on a narrow screen, so the words keep their place beside it.
    BoxWithConstraints(modifier.fillMaxWidth()) { Around(says, if (maxWidth < NARROW) pose.at(pose.unit * 0.84f) else pose, rim, full, ghost, open) }

private val NARROW = 300.dp

@Composable
private fun Around(says: Map<Piece, PieceSays>, pose: PhonePose, rim: () -> Float, full: (Piece) -> Float, ghost: Boolean, open: ((Piece) -> Unit)?) {
    val out = says.filterValues { it.mark == Mark.Out }.keys
    val line = Qefto.palette.ink.copy(alpha = 0.3f)
    val dot = Qefto.palette.ink
    val ring = Qefto.palette.surface
    // Where each line starts and the spot on its tile it leads to, set while laying out; empty where the words stand below.
    val lines = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<List<Pair<Offset, Offset>>>(emptyList(), androidx.compose.runtime.structuralEqualityPolicy()) }
    Layout(content = {
        PhoneFigure(full, pose = pose, out = out, rim = rim, ghost = ghost, onTile = open)
        (Piece.left + Piece.right).forEach { Word(it, says[it], end = it in Piece.right, open) }
    }, modifier = Modifier.fillMaxWidth().drawWithContent {
        drawContent()
        val one = 1.dp.toPx()
        for ((from, to) in lines.value) {
            val way = if (to.x > from.x) 1f else -1f
            // Level under the word, then a short bend to the tile where they aren't at the same height.
            val bend = Offset(to.x - way * maxOf(14.dp.toPx(), abs(to.y - from.y) + 8.dp.toPx()), from.y)
            drawPath(Path().apply { moveTo(from.x, from.y); lineTo(bend.x, bend.y); lineTo(to.x, to.y) }, line, style = Stroke(one))
            drawCircle(dot, 2.5.dp.toPx(), to)
            drawCircle(ring, 2.5.dp.toPx(), to, style = Stroke(one))
        }
    }) { parts, c ->
        val phone = parts[0].measure(Constraints())
        val words = parts.subList(1, 7)
        val gap = QeftoSpace.xs.roundToPx()
        val beside = (c.maxWidth - phone.width - 2 * gap) / 2
        val need = words.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        if (need <= beside) {
            val placed = words.map { it.measure(Constraints(minWidth = beside, maxWidth = beside)) }
            val height = maxOf(phone.height, placed.take(3).sumOf { it.height }, placed.drop(3).sumOf { it.height })
            val unit = pose.unit.toPx()
            val middle = figureMiddle(Size(phone.width.toFloat(), phone.height.toFloat()), unit)
            val x = (c.maxWidth - phone.width) / 2
            val y = (height - phone.height) / 2
            // The words on both sides share three lines, each at a height where the two tiles beside it stand.
            val feet = (0..5).map { i -> y + pose.on(Offset(5.6f, ROWS[i % 3]), 0f, unit, middle).y }
            layout(c.maxWidth, height) {
                phone.place(x, y)
                placed.forEachIndexed { i, word -> word.place(if (i < 3) 0 else c.maxWidth - beside, (feet[i] - word.height).toInt()) }
                lines.value = (0..5).map { i ->
                    val tile = pose.corners(words6[i], unit, middle).map { it + Offset(x.toFloat(), y.toFloat()) }
                    val (top, bottom) = if (i < 3) tile[0] to tile[3] else tile[1] to tile[2]
                    val at = ((feet[i] - top.y) / (bottom.y - top.y)).coerceIn(0.16f, 0.84f)
                    Offset(if (i < 3) 0f else c.maxWidth.toFloat(), feet[i]) to (top + (bottom - top) * at) + Offset(if (i < 3) 5.dp.toPx() else -5.dp.toPx(), 0f)
                }
            }
        } else {
            // Under the phone, two by two: the left words and the right ones in their own columns.
            val half = (c.maxWidth - QeftoSpace.m.roundToPx()) / 2
            val two = words.all { it.maxIntrinsicWidth(Constraints.Infinity) <= half }
            val wide = if (two) half else c.maxWidth
            val placed = words.map { it.measure(Constraints(minWidth = wide, maxWidth = wide)) }
            val order = if (two) (0..2).map { listOf(it, it + 3) } else (0..5).map { listOf(it) }
            val rows = order.map { row -> row.maxOf { placed[it].height } }
            val top = phone.height + QeftoSpace.s.roundToPx()
            layout(c.maxWidth, top + rows.sum()) {
                phone.place((c.maxWidth - phone.width) / 2, 0)
                lines.value = emptyList()
                var at = top
                order.forEachIndexed { r, row -> row.forEachIndexed { n, i -> placed[i].place(n * (half + QeftoSpace.m.roundToPx()), at) }; at += rows[r] }
            }
        }
    }
}

private val words6 = Piece.left + Piece.right
/** Where the three lines run, in the figure's units: each crosses a tile on the left and one on the right. */
private val ROWS = listOf(6.1f, 11.7f, 17.4f)

@Composable
private fun Word(piece: Piece, says: PieceSays?, end: Boolean, open: ((Piece) -> Unit)?) {
    val mark = says?.mark ?: Mark.Not
    val words = says?.words.orEmpty()
    // A marker rises behind the words while they're held (N-457): each line has its own stroke, as long as the line.
    val marker = rememberMarker()
    Column(Modifier.heightIn(min = 48.dp)
        .then(if (open == null) Modifier else Modifier.markerClickable(marker, piece.title) { open(piece) })
        .padding(bottom = QeftoSpace.xs + 2.dp)
        .clearAndSetSemantics { contentDescription = "${piece.title}: ${mark.title}. $words" },
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.Bottom), horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
        QeftoText(piece.title, Modifier.marked(marker), style = Qefto.type.label, maxLines = 1)
        Marked(mark, words, Modifier.marked(marker), maxLines = 1, end = end, held = { marker.share })
    }
}
