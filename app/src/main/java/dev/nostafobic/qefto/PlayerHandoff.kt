package dev.nostafobic.qefto

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup

/**
 * The player's picture and copies of its frame (rc23: ambient mode's light). beta89 carried the last frame between the
 * player and the floating box here too; the box went in 2.1.0 (N-352).
 */
internal object VideoHandoff {

    /** The SurfaceView or TextureView inside [root] (the player's picture), or null. */
    fun findPicture(root: View): View? {
        if (root is SurfaceView || root is TextureView) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) findPicture(root.getChildAt(i))?.let { return it }
        return null
    }

    /**
     * The frame showing in [view], scaled to at most [maxWidth] wide, to [done] on the main thread (null when it can't
     * be read, such as a protected video). A SurfaceView is copied by Android's PixelCopy; a TextureView reads itself.
     */
    /** The last time a failed copy was noted ([failed]), so the beta log gets one line a minute at most. */
    private var failedAt = 0L

    private fun failed(why: String) {
        val now = android.os.SystemClock.uptimeMillis()
        if (failedAt != 0L && now - failedAt < 60_000) return
        failedAt = now
        QeftoLog.w("player", "Reading the picture's frame failed: $why")
    }

    /** What PixelCopy's answer means, for the log. */
    internal fun reason(result: Int) = when (result) {
        PixelCopy.ERROR_TIMEOUT -> "it took too long"
        PixelCopy.ERROR_SOURCE_NO_DATA -> "no picture on the surface yet"
        PixelCopy.ERROR_SOURCE_INVALID -> "the surface can't be copied (protected, or gone)"
        PixelCopy.ERROR_DESTINATION_INVALID -> "the copy's bitmap wasn't accepted"
        else -> "the phone couldn't copy it (PixelCopy $result)"
    }

    fun capture(view: View, maxWidth: Int, done: (Bitmap?) -> Unit) {
        val w = view.width; val h = view.height
        if (w <= 0 || h <= 0) { done(null); return }
        val scale = (maxWidth.toFloat() / w).coerceAtMost(1f)
        val bw = (w * scale).toInt().coerceAtLeast(1); val bh = (h * scale).toInt().coerceAtLeast(1)
        when (view) {
            is TextureView -> done(runCatching { view.getBitmap(bw, bh) }.getOrNull())
            is SurfaceView -> {
                val bitmap = runCatching { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return done(null)
                val main = Handler(Looper.getMainLooper())
                runCatching {
                    PixelCopy.request(view, bitmap, { result ->
                        // rc24: why a copy failed, in the beta log (ambient mode, the carried frame).
                        if (result != PixelCopy.SUCCESS) failed("${reason(result)} (${view.width}×${view.height}, surface ${if (view.holder.surface.isValid) "there" else "gone"})")
                        done(if (result == PixelCopy.SUCCESS) bitmap else null)
                    }, main)
                }.onFailure { failed(it.toString()); done(null) }
            }
            else -> done(null)
        }
    }
}
