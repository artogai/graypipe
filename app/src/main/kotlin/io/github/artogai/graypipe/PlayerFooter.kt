package io.github.artogai.graypipe

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.ui.R as MediaR

/** Keep a single Media3 time bar and its scrub listeners across rotations. */
internal class PlayerFooter(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    private val position by lazy { findViewById<View>(MediaR.id.exo_position) }
    private val duration by lazy { findViewById<View>(MediaR.id.exo_duration) }
    private val timeline by lazy { findViewById<View>(MediaR.id.exo_progress) }
    private val buttons by lazy { findViewById<View>(R.id.playback_buttons) }
    private val separator by lazy { findViewById<View>(R.id.time_separator) }

    private val edge by lazy { findViewById<TextView>(R.id.live_edge) }
    private val window = Timeline.Window()
    private var visible = false
    private var shownSeconds = -1L
    private val tick = Runnable { refresh() }

    var livePlayer: Player? = null
        set(value) {
            if (field === value) return
            field = value
            val live = value != null
            edge.visibility = if (live) VISIBLE else GONE
            position.visibility = if (live) GONE else VISIBLE
            duration.visibility = position.visibility
            refresh()
        }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        refresh()
    }

    // Compare with the position LIVE would seek to. HLS deliberately buffers behind the newest segment.
    fun behindSeconds(positionMs: Long): Long {
        val player = livePlayer ?: return 0
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return 0
        timeline.getWindow(player.currentMediaItemIndex, window)
        val target = window.liveConfiguration?.targetOffsetMs ?: C.TIME_UNSET
        val offset = player.currentLiveOffset
        val lag = if (target != C.TIME_UNSET && offset != C.TIME_UNSET) {
            offset - target + (player.currentPosition - positionMs)
        } else {
            window.defaultPositionMs - positionMs
        }
        return if (lag <= 5_000) 0 else (lag + 500) / 1000
    }

    fun scrubbing(active: Boolean) {
        if (livePlayer == null) return
        // Keep the bar's start fixed under the finger while the bubble shows the target.
        edge.visibility = if (active) INVISIBLE else VISIBLE
        refresh()
    }

    private fun refresh() {
        removeCallbacks(tick)
        val player = livePlayer ?: return
        if (!visible || edge.visibility != VISIBLE) return
        val seconds = behindSeconds(player.currentPosition)
        if (shownSeconds != seconds) {
            shownSeconds = seconds
            val dot = if (seconds == 0L) context.getColor(R.color.playback_red) else 0xFFAAAAAA.toInt()
            edge.text = buildSpannedString {
                if (seconds > 0) append("−" + time(seconds * 1000) + "   ")
                color(dot) { append("●") }
                append(" ")
                append(context.getString(R.string.live))
            }
        }
        postDelayed(tick, 500)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = width - paddingLeft - paddingRight
        val wide = width >= 520 * resources.displayMetrics.density
        val top = Gravity.TOP or Gravity.START
        val live = livePlayer != null
        separator.visibility = if (wide || live) GONE else VISIBLE
        if (live) {
            measureChild(edge, widthMeasureSpec, heightMeasureSpec)
        } else {
            measureChild(position, widthMeasureSpec, heightMeasureSpec)
            measureChild(duration, widthMeasureSpec, heightMeasureSpec)
            if (!wide) measureChild(separator, widthMeasureSpec, heightMeasureSpec)
        }
        measureChild(buttons, widthMeasureSpec, heightMeasureSpec)
        val row = buttons.measuredHeight
        val secondLine = if (wide) 0 else row * 4 / 5
        val timeWidth = if (live) edge.measuredWidth else position.measuredWidth
        val durationWidth = if (live) 0 else duration.measuredWidth
        val endStart = if (wide) available - buttons.measuredWidth - durationWidth
            else timeWidth + separator.measuredWidth
        (duration.layoutParams as LayoutParams).apply {
            gravity = top
            leftMargin = endStart
        }
        (separator.layoutParams as LayoutParams).leftMargin = timeWidth
        (timeline.layoutParams as LayoutParams).apply {
            topMargin = secondLine
            // Media3 reserves space below exo_progress for its stock bottom bar. Our buttons share this row.
            bottomMargin = 0
            leftMargin = if (wide) timeWidth else 0
            rightMargin = if (wide) buttons.measuredWidth + durationWidth else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
