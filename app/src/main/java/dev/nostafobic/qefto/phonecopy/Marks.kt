package dev.nostafobic.qefto.phonecopy

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr

/**
 * Switch's marks (docs/v3/README.md › The four marks), the same everywhere. The words always stand beside one, and TalkBack
 * says what it means, so nobody has to know the shapes or see the colours.
 */
enum class Mark(private val called: String) {
    /** Solid: it's off this phone and has arrived. */
    Safe(msg("Safe")),
    /** Hollow: not yet. */
    Not(msg("Not safe yet")),
    /** Half: Qefto can't know it; the person said so. */
    Said(msg("You said so")),
    /** Dotted: Qefto can't see it. */
    Blind(msg("Qefto can't see this")),
    /** Dotted and quiet: left out on purpose. */
    Out(msg("Left out"));

    val title: String get() = tr(called)
}

@Composable
internal fun MarkDot(mark: Mark, modifier: Modifier = Modifier, size: Dp = MARK) {
    val p = Qefto.palette
    Canvas(modifier.size(size)) {
        val line = 1.5.dp.toPx()
        val round = CornerRadius(4.dp.toPx() * (size.toPx() / MARK.toPx()))
        val at = Offset(line / 2f, line / 2f)
        val box = Size(this.size.width - line, this.size.height - line)
        val inner = CornerRadius((round.x - line / 2f).coerceAtLeast(0f))
        when (mark) {
            Mark.Safe -> drawRoundRect(p.accent, Offset.Zero, this.size, round)
            Mark.Not -> drawRoundRect(p.caution, at, box, inner, style = Stroke(line))
            Mark.Said -> {
                clipRect(right = this.size.width / 2f) { drawRoundRect(p.ink, Offset.Zero, this@Canvas.size, round) }
                drawRoundRect(p.ink, at, box, inner, style = Stroke(line))
            }
            Mark.Blind, Mark.Out -> drawRoundRect(p.muted, at, box, inner, style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(line, line * 1.4f))))
        }
    }
}

/** A mark with its words. What isn't safe yet is said in the warning colour, which keeps its contrast in every theme. */
@Composable
internal fun Marked(mark: Mark, words: String, modifier: Modifier = Modifier, style: TextStyle = Qefto.type.callout, maxLines: Int = Int.MAX_VALUE, end: Boolean = false,
    /** How far a marker has risen behind it: on that the words are in their own colour, so they stay readable. */ held: () -> Float = { 0f }) {
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = "${mark.title}. $words" }, Arrangement.spacedBy(QeftoSpace.xs + 2.dp, if (end) Alignment.End else Alignment.Start), Alignment.Top) {
        // In the middle of the first line, however large the letters are.
        val line = with(androidx.compose.ui.platform.LocalDensity.current) { style.lineHeight.takeIf { it.isSp }?.toDp() ?: 18.dp }
        MarkDot(mark, Modifier.padding(top = ((line - MARK) / 2f).coerceAtLeast(0.dp)))
        val over by remember(held) { derivedStateOf { held() > 0.5f } }
        QeftoText(words, style = style, color = if (over) QeftoColors.White else if (mark == Mark.Not) QeftoColors.Caution else QeftoColors.Muted, maxLines = maxLines)
    }
}

internal val MARK = 12.dp
