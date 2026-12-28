package io.github.artogai.graypipe

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt
import androidx.media3.ui.R as MediaR

@UnstableApi
internal class PlayerMenu(private val parent: PlayerView) {
    private val context = parent.context
    private fun dp(n: Int) = (n * parent.resources.displayMetrics.density).roundToInt()
    private val center = parent.findViewById<View>(MediaR.id.exo_center_controls)
    private val footer = parent.findViewById<View>(R.id.player_footer)
    private val actions = parent.findViewById<ViewGroup>(R.id.player_actions)
    private val timeout = parent.controllerShowTimeoutMs
    private var active: View? = null
    private var generation = 0

    private fun bounds(view: View) = Rect().also {
        view.getDrawingRect(it)
        parent.offsetDescendantRectToMyCoords(view, it)
    }

    private val overlay = object : FrameLayout(context) {
        // Allow switching directly to another action without passing taps to the video.
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                for (i in 0 until actions.childCount) {
                    val button = actions.getChildAt(i)
                    if (button !== active && bounds(button).contains(event.x.toInt(), event.y.toInt())) {
                        return false
                    }
                }
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply { setOnClickListener { dismiss() } }

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = dismiss()
    }
    private val resize = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (r - l != oldR - oldL || b - t != oldB - oldT) dismiss()
    }

    private fun anchor(title: Int): View = parent.findViewById(when (title) {
        R.string.speed -> R.id.speed
        R.string.quality -> R.id.quality
        R.string.captions -> R.id.captions
        R.string.link_options -> R.id.copy_link
        else -> R.id.more
    })

    /** A dismissed or superseded network request must never reopen its menu. */
    fun loading(title: Int): () -> Boolean {
        val spinner = ProgressBar(context).apply { contentDescription = context.getString(title) }
        val panel = FrameLayout(context).apply {
            addView(spinner, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        present(anchor(title), panel, dp(112), dp(56))
        val token = generation
        return { active != null && generation == token }
    }

    fun show(title: Int, options: List<String>, selected: Int, select: (Int) -> Unit) {
        val width = dp(when (title) {
            R.string.quality, R.string.speed -> 132
            R.string.more -> 164
            R.string.link_options -> 228
            R.string.chapters -> 332
            else -> 260
        })
        val heading = title == R.string.audio_tracks || title == R.string.chapters || title == R.string.captions
        val headingHeight = if (heading) dp(40) else 0
        // Slightly lower rows are better than a list that scrolls by a few pixels.
        val fitting = (room(anchor(title)) - headingHeight) / options.size.coerceAtLeast(1)
        val rowHeight = if (fitting >= dp(40)) minOf(fitting, dp(48)) else dp(48)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (heading) addView(TextView(context).apply {
                setText(title)
                setTextColor(Color.LTGRAY)
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(16), 0, 0, 0)
            }, -1, headingHeight)
        }
        val list = ListView(context).apply {
            divider = null
            contentDescription = context.getString(title)
            adapter = object : BaseAdapter() {
                override fun getCount() = options.size
                override fun getItem(position: Int) = options[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                    val row = recycled as? TextView ?: TextView(context).apply {
                        layoutParams = AbsListView.LayoutParams(-1, rowHeight)
                        gravity = Gravity.CENTER_VERTICAL
                        textSize = 16f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPaddingRelative(dp(16), 0, dp(16), 0)
                    }
                    row.text = getItem(position)
                    row.isSelected = position == selected
                    row.setTextColor(Color.WHITE)
                    row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                        if (position == selected) R.drawable.ic_check else 0, 0)
                    return row
                }
            }
            setOnItemClickListener { _, _, index, _ ->
                if (title != R.string.more) dismiss()
                select(index)
            }
        }
        panel.addView(list, -1, -1)
        present(anchor(title), panel, width, headingHeight + rowHeight * options.size)
        if (selected > 0) list.setSelectionFromTop(selected, rowHeight)
    }

    /** The largest height of a menu below [button]. */
    private fun room(button: View) = minOf(dp(420), parent.height - bounds(button).bottom - dp(5) - dp(8))

    private fun present(button: View, panel: View, desiredWidth: Int, desiredHeight: Int) {
        if (!parent.isAttachedToWindow) return
        val rect = bounds(button)
        val margin = dp(8)
        val width = minOf(desiredWidth, parent.width - 2 * margin)
        val top = rect.bottom + dp(5)
        val height = minOf(desiredHeight, room(button))
        if (width <= 0 || height < dp(48)) return dismiss()
        val left = (rect.centerX() - width / 2).coerceIn(margin, parent.width - width - margin)
        generation++
        if (active == null) {
            parent.controllerShowTimeoutMs = 0
            parent.showController()
            center.visibility = View.INVISIBLE
            footer.visibility = View.INVISIBLE
            parent.addView(overlay, -1, -1)
            parent.addOnLayoutChangeListener(resize)
            parent.findViewTreeOnBackPressedDispatcherOwner()?.onBackPressedDispatcher?.addCallback(back)
            back.isEnabled = true
        }
        active?.foreground = null
        active = button
        button.foreground = InsetDrawable(GradientDrawable().apply {
            setColor(0x36FFFFFF)
            cornerRadius = dp(10).toFloat()
        }, dp(3), dp(5), dp(3), dp(5))
        overlay.removeAllViews()
        panel.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.argb(235, 25, 25, 28))
        }
        panel.elevation = dp(6).toFloat()
        panel.clipToOutline = true
        panel.isClickable = true
        overlay.layoutDirection = View.LAYOUT_DIRECTION_LTR
        panel.layoutDirection = parent.layoutDirection
        overlay.addView(panel, FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.START).apply {
            leftMargin = left
            topMargin = top
        })
        panel.pivotX = rect.exactCenterX() - left
        panel.pivotY = 0f
        panel.alpha = 0f
        panel.scaleX = .9f
        panel.scaleY = .8f
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(135).setInterpolator(DecelerateInterpolator()).start()
    }

    fun dismiss() {
        val button = active ?: return
        button.foreground = null
        active = null
        back.remove()
        parent.removeOnLayoutChangeListener(resize)
        parent.removeView(overlay)
        overlay.removeAllViews()
        center.visibility = View.VISIBLE
        footer.visibility = View.VISIBLE
        parent.controllerShowTimeoutMs = timeout
        parent.hideController()
    }
}
