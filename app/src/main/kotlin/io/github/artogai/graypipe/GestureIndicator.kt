package io.github.artogai.graypipe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.withScale
import androidx.core.view.isVisible

/** A single transient overlay. Vertical gestures use a ring, taps use directional arrows. */
internal class GestureIndicator(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 17f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 4 * dp
        setShadowLayer(3 * dp, 0f, dp, Color.BLACK)
    }
    private val triangle = Path().apply {
        moveTo(0f, -9 * dp)
        lineTo(14 * dp, 0f)
        lineTo(0f, 9 * dp)
        close()
    }
    private val icons = listOf(R.drawable.ic_brightness, R.drawable.ic_volume, R.drawable.ic_muted)
        .associateWith { context.getDrawable(it)!! }
    private var icon = 0
    private var level = 0
    private var label = ""
    private var direction = 0
    private var started = 0L
    private val dismiss = Runnable { isVisible = false }

    init { isVisible = false }

    fun level(iconId: Int, percent: Int, description: Int) {
        if (isVisible && iconId == icon && percent == level) return
        removeCallbacks(dismiss)
        icon = iconId
        level = percent
        contentDescription = context.getString(description, percent)
        translationX = 0f
        translationY = 0f
        isVisible = true
        invalidate()
    }

    fun message(text: String, side: Int = 0) {
        removeCallbacks(dismiss)
        label = text
        contentDescription = text
        icon = 0
        direction = side
        started = SystemClock.uptimeMillis()
        val parent = parent as View
        translationX = side * parent.width * .27f
        translationY = if (side == 0) -parent.height * .27f else 0f
        isVisible = true
        if (side != 0) postDelayed(dismiss, 450)
        invalidate()
    }

    fun hide() {
        removeCallbacks(dismiss)
        isVisible = false
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, height / 2f)
        if (icon != 0) {
            val radius = 54 * dp
            pen.style = Paint.Style.FILL
            pen.color = 0x66000000
            pen.clearShadowLayer()
            canvas.drawCircle(0f, 0f, radius, pen)
            pen.style = Paint.Style.STROKE
            pen.color = 0x60FFFFFF
            canvas.drawCircle(0f, 0f, radius, pen)
            pen.color = Color.WHITE
            pen.setShadowLayer(3 * dp, 0f, dp, Color.BLACK)
            canvas.drawArc(-radius, -radius, radius, radius, -90f, level * 3.6f, false, pen)
            val half = (27 * dp).toInt()
            icons.getValue(icon).apply {
                setBounds(-half, -half, half, half)
                draw(canvas)
            }
            return
        }
        pen.style = Paint.Style.FILL
        if (direction != 0) {
            val elapsed = SystemClock.uptimeMillis() - started
            canvas.withScale(direction.toFloat(), 1f) {
                translate(-25 * dp, -10 * dp)
                repeat(3) { index ->
                    pen.alpha = if (elapsed / 95 == index.toLong()) 255 else 175
                    drawPath(triangle, pen)
                    translate(18 * dp, 0f)
                }
            }
            if (elapsed < 285) postInvalidateOnAnimation()
        }
        pen.alpha = 255
        canvas.drawText(label, 0f, dp * (if (direction == 0) 6 else 21), pen)
    }
}
