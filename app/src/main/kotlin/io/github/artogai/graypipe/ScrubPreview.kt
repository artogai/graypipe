package io.github.artogai.graypipe

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt
import androidx.media3.ui.R as MediaR

/** One preview per player. Only the most recent finger position can update the picture. */
@UnstableApi
internal class ScrubPreview(
    private val playerView: PlayerView,
    private val videoId: VideoId,
    private val provider: StoryboardProvider,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bar = playerView.findViewById<View>(MediaR.id.exo_progress)
    private val center = playerView.findViewById<View>(MediaR.id.exo_center_controls)
    private val header = playerView.findViewById<View>(MediaR.id.exo_top_controls)
    private val footer = playerView.findViewById<View>(MediaR.id.exo_bottom_bar)
    private val buttons = playerView.findViewById<View>(R.id.playback_buttons)
    private val bubble = PreviewBubble(playerView.context)
    private val sheets = object : LruCache<Int, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }
    private var board: Storyboard? = null
    private var overview: Bitmap? = null
    private var started = false
    private var metadata: Job? = null
    private var request: Job? = null
    private var pending: Int? = null
    private var position = 0L
    private var retryAt = 0L
    private val location = IntArray(2)

    init {
        playerView.addView(bubble, FrameLayout.LayoutParams(
            bubble.dp(196), bubble.dp(122), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = bubble.dp(46) })
    }

    fun show(positionMs: Long, duration: Long, chapter: String?) {
        position = positionMs
        center.visibility = View.INVISIBLE
        header.visibility = View.INVISIBLE
        buttons.visibility = View.INVISIBLE
        footer.background.alpha = 0
        bubble.visibility = View.VISIBLE
        bubble.caption(positionMs + 500L, chapter) // Match Media3 rounding to the nearest second.
        playerView.getLocationInWindow(location)
        val left = location[0]
        bar.getLocationInWindow(location)
        val x = location[0] - left + bar.width * (positionMs.toFloat() / duration.coerceAtLeast(1))
        val width = bubble.layoutParams.width
        val padding = bubble.dp(6)
        bubble.translationX = (x - width / 2).coerceIn(
            padding.toFloat(), (playerView.width - width - padding).coerceAtLeast(padding).toFloat(),
        ) - (playerView.width - width) / 2f
        if (board != null) {
            frame()
        } else if (metadata?.isActive != true && SystemClock.elapsedRealtime() >= retryAt) {
            started = false
            metadata = scope.launch {
                delay(100) // A quick tap seeks without a network request.
                started = true
                val result = provider.storyboard(videoId)
                if (result == null) {
                    retryAt = SystemClock.elapsedRealtime() + 30_000
                    return@launch
                }
                overview = result.overview?.let { grid ->
                    withContext(Dispatchers.IO) { grid.loadSheet(0)?.let(::decode) }
                }
                board = result
                if (bubble.isVisible) frame()
            }
        }
    }

    private fun frame() {
        val spec = board?.detail ?: return
        val target = spec.frameAt(position)
        val cached = sheets.get(target.sheet)
        val fallback = board?.overview
        if (cached == null && fallback != null) {
            bubble.picture(overview, fallback, fallback.frameAt(position))
        } else {
            bubble.picture(cached, spec, target)
        }
        if (pending == target.sheet) return
        request?.cancel()
        pending = null
        if (cached != null || SystemClock.elapsedRealtime() < retryAt) return
        pending = target.sheet
        request = scope.launch {
            delay(85)
            val bitmap = withContext(Dispatchers.IO) {
                spec.loadSheet(target.sheet)?.let(::decode)
            }
            pending = null
            if (bitmap == null) {
                retryAt = SystemClock.elapsedRealtime() + 5_000
                return@launch
            }
            sheets.put(target.sheet, bitmap)
            val current = spec.frameAt(position)
            if (current.sheet == target.sheet && bubble.isVisible) {
                bubble.picture(bitmap, spec, current)
            }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 1..4096 || options.outHeight !in 1..4096 ||
            options.outWidth * options.outHeight > 2_000_000
        ) return null
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    fun hide() {
        center.visibility = View.VISIBLE
        header.visibility = View.VISIBLE
        buttons.visibility = View.VISIBLE
        footer.background.alpha = 255
        bubble.visibility = View.GONE
        if (metadata?.isActive == true && !started) metadata?.cancel()
        request?.cancel()
        pending = null
    }

    fun release() {
        scope.cancel()
        sheets.evictAll()
        playerView.removeView(bubble)
    }
}

/** Draw from the cached sheet directly, without allocating a new bitmap on every move. */
private class PreviewBubble(context: Context) : View(context) {
    fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        color = Color.argb(170, 0, 0, 0)
    }
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(13).toFloat()
        textAlign = Paint.Align.CENTER
    }
    private val src = Rect()
    private val dst = RectF()
    private var image: Bitmap? = null
    private var seconds = -1L
    private var timestamp = ""
    private var title: String? = null
    private var chapter = ""

    fun caption(ms: Long, name: String?) {
        if (seconds != ms / 1000) {
            seconds = ms / 1000
            timestamp = time(ms)
        }
        if (title != name) {
            title = name
            chapter = android.text.TextUtils.ellipsize(
                name.orEmpty(), text, dp(184).toFloat(), android.text.TextUtils.TruncateAt.END,
            ).toString()
        }
        invalidate()
    }

    fun picture(bitmap: Bitmap?, board: PreviewGrid, frame: PreviewFrame) {
        val x = frame.column * board.width
        val y = frame.row * board.height
        src.set(x, y, x + board.width, y + board.height)
        image = bitmap?.takeIf { src.intersect(0, 0, it.width, it.height) }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val center = width / 2f
        val captionHeight = dp(if (chapter.isEmpty()) 24 else 42)
        val pictureHeight = if (image == null) 0 else dp(72)
        val top = (height - captionHeight - pictureHeight - dp(6)).toFloat()
        val radius = dp(8).toFloat()
        val captionWidth = maxOf(text.measureText(timestamp), text.measureText(chapter)) / 2f + dp(5)
        canvas.drawRoundRect(center - captionWidth, height - captionHeight.toFloat(),
            center + captionWidth, height.toFloat(), radius, radius, fill)
        image?.let {
            val scale = minOf(dp(128).toFloat() / src.width(), pictureHeight.toFloat() / src.height())
            val half = src.width() * scale / 2
            val middle = top + pictureHeight / 2f
            dst.set(center - half, middle - src.height() * scale / 2, center + half, middle + src.height() * scale / 2)
            fill.alpha = 255
            canvas.drawBitmap(it, src, dst, fill)
            fill.alpha = 170
        }
        if (chapter.isNotEmpty()) {
            text.color = Color.WHITE
            canvas.drawText(chapter, center, (height - dp(26)).toFloat(), text)
        }
        text.color = Color.WHITE
        canvas.drawText(timestamp, center, (height - dp(7)).toFloat(), text)
    }
}
