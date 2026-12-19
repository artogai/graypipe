package io.github.artogai.graypipe

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.media3.ui.R as MediaR

/** Keep a single Media3 time bar and its scrub listeners across rotations. */
internal class PlayerFooter(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    private val position by lazy { findViewById<View>(MediaR.id.exo_position) }
    private val duration by lazy { findViewById<View>(MediaR.id.exo_duration) }
    private val timeline by lazy { findViewById<View>(MediaR.id.exo_progress) }
    private val buttons by lazy { findViewById<View>(R.id.playback_buttons) }
    private val separator by lazy { findViewById<View>(R.id.time_separator) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = width - paddingLeft - paddingRight
        val wide = width >= 520 * resources.displayMetrics.density
        val top = Gravity.TOP or Gravity.START
        separator.visibility = if (wide) GONE else VISIBLE
        measureChild(position, widthMeasureSpec, heightMeasureSpec)
        measureChild(duration, widthMeasureSpec, heightMeasureSpec)
        measureChild(buttons, widthMeasureSpec, heightMeasureSpec)
        if (!wide) measureChild(separator, widthMeasureSpec, heightMeasureSpec)
        val row = buttons.measuredHeight
        val secondLine = if (wide) 0 else row * 4 / 5
        val timeWidth = position.measuredWidth
        val endStart = if (wide) available - buttons.measuredWidth - duration.measuredWidth
            else timeWidth + separator.measuredWidth
        (duration.layoutParams as LayoutParams).apply {
            gravity = top
            leftMargin = endStart
        }
        (separator.layoutParams as LayoutParams).leftMargin = timeWidth
        (timeline.layoutParams as LayoutParams).apply {
            topMargin = secondLine
            leftMargin = if (wide) timeWidth else 0
            rightMargin = if (wide) buttons.measuredWidth + duration.measuredWidth else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
