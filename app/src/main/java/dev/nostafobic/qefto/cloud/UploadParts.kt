package dev.nostafobic.qefto.cloud

/**
 * How long an encrypted upload's parts are. A part that's cut off starts again from its beginning, and until 3.0.0-rc1 that
 * was up to 512 MB: minutes of sending lost at each pause, and a smaller file always began from zero. Now a file goes in about
 * sixteen parts, none shorter than 8 MB and none longer than 64, so a pause costs a minute at most on a slow line (N-455).
 * Files already in the cloud stay as they are: each keeps its own parts.
 */
internal object UploadParts {
    private const val MB = 1L shl 20
    const val SHORTEST = 8 * MB
    const val LONGEST = 64 * MB
    private const val PIECES = 16
    /** A file's entry lists its parts and has to fit in one message (4,096 characters), which has room for about twice this many. */
    const val MOST = 96

    /** The part size for a file of [total] stored bytes (below 0: not known), longer than [LONGEST] only for a very large one and never over [largest]. */
    fun limit(total: Long, largest: Long): Long {
        if (total < 0) return largest
        fun each(pieces: Int) = ((total + pieces - 1) / pieces + MB - 1) / MB * MB
        return maxOf(each(PIECES).coerceIn(SHORTEST, LONGEST), each(MOST)).coerceAtMost(largest)
    }
}
