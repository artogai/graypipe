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
    private val info = playerView.findViewById<View>(R.id.playback_info)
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
            bubble.dp(164), bubble.dp(146), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = bubble.dp(60) })
    }

    fun show(positionMs: Long, duration: Long, chapter: String?) {
        position = positionMs
        center.visibility = View.INVISIBLE
        info.visibility = View.INVISIBLE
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
        info.visibility = View.VISIBLE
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
        color = Color.rgb(24, 28, 35)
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
                name.orEmpty(), text, dp(148).toFloat(), android.text.TextUtils.TruncateAt.END,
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
        val captionHeight = dp(if (chapter.isEmpty()) 30 else 48)
        val pictureHeight = if (image == null) 0 else dp(90)
        val top = (height - captionHeight - pictureHeight - dp(2)).toFloat()
        val radius = dp(8).toFloat()
        canvas.drawRoundRect(0f, top, width.toFloat(), height.toFloat(), radius, radius, fill)
        image?.let {
            val scale = minOf(dp(160).toFloat() / src.width(), pictureHeight.toFloat() / src.height())
            val half = src.width() * scale / 2
            val middle = top + dp(2) + pictureHeight / 2f
            dst.set(center - half, middle - src.height() * scale / 2, center + half, middle + src.height() * scale / 2)
            canvas.drawBitmap(it, src, dst, fill)
        }
        if (chapter.isNotEmpty()) {
            text.color = Color.WHITE
            canvas.drawText(chapter, center, (height - dp(29)).toFloat(), text)
        }
        text.color = Color.WHITE
        canvas.drawText(timestamp, center, (height - dp(10)).toFloat(), text)
    }
}
