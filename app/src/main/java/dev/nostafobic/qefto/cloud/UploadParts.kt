package dev.nostafobic.qefto.cloud

import android.content.Context
import android.os.Process
import android.os.SystemClock
import dev.nostafobic.qefto.QeftoLog

/**
 * 3.0.0 part 1, point 3: how long an encrypted upload's parts are. A part that's cut off starts again from its beginning, and
 * at 512 MB that's minutes of sending lost each time the phone ends Qefto. Once it has done that in the middle of an
 * upload, this phone's parts are [SMALL]. Files already in the cloud stay as they are: each keeps its own parts.
 */
internal object UploadParts {
    const val SMALL = 128L shl 20
    /** A file's entry lists its parts and has to fit in one message (4,096 characters), which has room for about twice this many. */
    const val MOST = 96
    private const val MB = 1L shl 20

    /** The part size for a file of [total] stored bytes (below 0: not known): [small] where it's set, longer for a very large file, never over [largest]. */
    fun limit(total: Long, largest: Long, small: Long?): Long {
        if (small == null || small >= largest || total < 0) return largest
        val needed = (total + MOST - 1) / MOST
        return if (needed <= small) small else ((needed + MB - 1) / MB * MB).coerceAtMost(largest)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("qefto.uploads", Context.MODE_PRIVATE)

    fun small(context: Context): Long? = SMALL.takeIf { prefs(context).getBoolean("small", false) }

    /** An upload carries on from [entry]: when an earlier Qefto wrote it, that one was ended in the middle. */
    fun cutOff(context: Context, entry: UploadJournals.Entry, started: Long = processStart()) {
        if (!entry.state.encrypted || entry.state.size <= SMALL || entry.updated >= started || small(context) != null) return
        prefs(context).edit().putBoolean("small", true).apply()
        QeftoLog.i("cloud", "An upload was cut off when Qefto was ended: parts are ${SMALL shr 20} MB on this phone from now on")
    }

    private fun processStart() = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
}
