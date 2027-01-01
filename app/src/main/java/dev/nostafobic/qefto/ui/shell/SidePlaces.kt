package dev.nostafobic.qefto.ui.shell

import androidx.compose.runtime.Immutable

/**
 * 3.0.0 (docs/v3/14-fifth-side.md): the logo has four pieces and Qefto has more sides than that. Four are in [front], one
 * on each piece, clockwise from the top; any piece can have one more on its [back]. Every side is somewhere, once.
 */
@Immutable
data class SidePlaces(val front: List<Side>, val back: List<Side?>) {
    /** The piece [side] is on, on either face: the one the top bar's logo marks. */
    fun piece(side: Side): Int = front.indexOf(side).takeIf { it >= 0 } ?: back.indexOf(side).coerceAtLeast(0)

    /** Piece [k] turned over for good: its back comes to the front. As it is where there's nothing on its back. */
    fun turnedOver(k: Int): SidePlaces {
        val behind = back[k] ?: return this
        return SidePlaces(front.with(k, behind), back.with(k, front[k]))
    }

    /** [side] in front on piece [k]; the one that was there goes where [side] was. */
    fun inFront(k: Int, side: Side): SidePlaces {
        val was = front[k]
        if (was == side) return this
        val other = front.indexOf(side)
        return if (other >= 0) copy(front = front.with(other, was).with(k, side))
        else SidePlaces(front.with(k, side), back.with(back.indexOf(side), was))
    }

    /** The side on a back, [side], moved to the back of piece [k]; what was on that back takes its place. */
    fun behind(k: Int, side: Side): SidePlaces {
        val from = back.indexOf(side)
        if (from < 0 || from == k) return this
        return copy(back = back.with(from, back[k]).with(k, side))
    }

    /** As it's saved: "media,hub,cloud/switch,files". */
    val key: String get() = front.indices.joinToString(",") { k -> front[k].key + (back[k]?.let { "/" + it.key } ?: "") }

    companion object {
        /** As Qefto comes: the four sides where they have always been, and Switch on the back of Cloud. */
        val Default = SidePlaces(listOf(Side.Media, Side.Hub, Side.Cloud, Side.Files), listOf(null, null, Side.Switch, null))

        /** What [key] saved, or [Default] for anything that isn't every side once on four pieces (a side a newer Qefto brought is missing in an older save). */
        fun read(text: String?): SidePlaces {
            val pieces = text.orEmpty().split(',').map { it.split('/') }
            if (pieces.size != Default.front.size || pieces.any { it.size > 2 }) return Default
            val front = pieces.map { side(it[0]) ?: return Default }
            val back = pieces.map { if (it.size < 2) null else side(it[1]) ?: return Default }
            return if ((front + back.filterNotNull()).sortedBy { it.ordinal } == Side.entries.toList()) SidePlaces(front, back) else Default
        }

        private fun side(key: String): Side? = Side.entries.firstOrNull { it.key == key }
        private fun <T> List<T>.with(at: Int, value: T): List<T> = mapIndexed { i, old -> if (i == at) value else old }
    }
}
