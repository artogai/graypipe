package io.github.artogai.graypipe

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import kotlin.math.roundToInt

internal class PlayerMenu(private val parent: FrameLayout, private val onOpen: () -> Unit) {
    private val context = parent.context
    private fun dp(n: Int) = (n * parent.resources.displayMetrics.density).roundToInt()
    private val overlay = FrameLayout(context).apply {
        setOnClickListener { dismiss() }
    }
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = dismiss()
    }
    private val resize = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (r - l != oldR - oldL || b - t != oldB - oldT) dismiss()
    }

    fun show(title: Int, options: List<String>, selected: Int, select: (Int) -> Unit) {
        dismiss()
        if (!parent.isAttachedToWindow) return
        onOpen()
        val wide = title == R.string.chapters || title == R.string.audio_tracks ||
            title == R.string.captions || title == R.string.link_options
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.rgb(30, 30, 34))
            }
            elevation = dp(6).toFloat()
            clipToOutline = true
            isClickable = true
        }
        panel.addView(TextView(context).apply {
            setText(title)
            setTextColor(Color.LTGRAY)
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), 0, 0, 0)
        }, -1, dp(44))
        val portrait = parent.height > parent.width
        val columns = if (portrait && !wide && parent.width >= dp(304)) 2 else 1
        val list = GridView(context).apply {
            numColumns = columns
            adapter = object : BaseAdapter() {
                override fun getCount() = options.size
                override fun getItem(position: Int) = options[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                    val row = recycled as? TextView ?: TextView(context).apply {
                        layoutParams = AbsListView.LayoutParams(-1, dp(48))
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
                dismiss()
                select(index)
            }
        }
        panel.addView(list, -1, -1)
        val width = minOf(dp(if (wide || columns == 2) 360 else 174), parent.width - dp(24))
        val rows = (options.size + columns - 1) / columns
        val limit = if (portrait) maxOf(dp(192), (parent.height - parent.width * 9 / 16) / 2 - dp(20)) else dp(420)
        val height = minOf(dp(44 + 48 * rows), parent.height - dp(24), limit)
        val params = FrameLayout.LayoutParams(width, height, Gravity.TOP or (if (portrait) Gravity.CENTER_HORIZONTAL else Gravity.END)).apply {
            if (!portrait) marginEnd = dp(12)
            topMargin = if (portrait) parent.height - height - dp(12) else minOf(dp(60), parent.height - height - dp(12))
        }
        overlay.addView(panel, params)
        parent.addView(overlay, -1, -1)
        parent.addOnLayoutChangeListener(resize)
        parent.findViewTreeOnBackPressedDispatcherOwner()?.onBackPressedDispatcher?.addCallback(back)
        back.isEnabled = true
        if (selected >= columns * ((height - dp(44)) / dp(48))) list.setSelection(selected)
    }

    fun dismiss() {
        back.remove()
        parent.removeOnLayoutChangeListener(resize)
        parent.removeView(overlay)
        overlay.removeAllViews()
    }
}
