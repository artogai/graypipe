package io.github.artogai.graypipe

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.provider.Settings
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlin.math.abs
import kotlin.math.roundToInt

@UnstableApi
internal class PlayerGestures(
    private val view: PlayerView,
    private val window: Window,
    private val player: Player,
) : GestureDetector.SimpleOnGestureListener() {
    private val context = view.context
    private val audio = context.getSystemService(AudioManager::class.java)
    private val originalBrightness = window.attributes.screenBrightness
    private var changedBrightness = false
    private var brightness = false
    private var start = 0f
    private var maxVolume = 1
    private var vertical: Boolean? = null
    private var released = false
    private var previousSpeed: Float? = null
    private var tapSide = 0
    private var skippedMs = 0L
    private var lastTap = 0L
    private val singleTap = Runnable {
        tapSide = 0
        if (!released) view.performClick()
    }
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()
    private val indicator = TextView(context).apply {
        isVisible = false
        textSize = 16f
        setTextColor(Color.WHITE)
        setPadding(dp(18), dp(12), dp(18), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(0xDF18181B.toInt())
        }
    }
    private val hide = Runnable { indicator.isVisible = false }

    init {
        view.addView(indicator, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val detector = GestureDetector(context, this).apply { setOnDoubleTapListener(null) }
        // PlayerView dispatches to buttons and the time bar before this listener.
        @Suppress("ClickableViewAccessibility") // Single taps call performClick via singleTap.
        view.setOnTouchListener { _, event ->
            if (event.pointerCount > 1) vertical = false
            detector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL ||
                event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
            ) {
                previousSpeed?.let {
                    player.setPlaybackSpeed(it)
                    previousSpeed = null
                    indicator.isVisible = false
                }
            }
            true
        }
    }

    override fun onDown(e: MotionEvent): Boolean {
        vertical = null
        return true
    }

    override fun onLongPress(e: MotionEvent) {
        if (released || !player.playWhenReady || vertical != null) return
        resetTaps()
        previousSpeed = player.playbackParameters.speed
        player.setPlaybackSpeed(2f)
        indicator.removeCallbacks(hide)
        indicator.text = context.getString(R.string.boost)
        indicator.translationX = 0f
        indicator.translationY = -view.height * .22f
        indicator.isVisible = true
    }

    private fun resetTaps() {
        view.removeCallbacks(singleTap)
        tapSide = 0
        skippedMs = 0
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        if (released) return false
        val side = when {
            e.x < view.width * .4f -> -1
            e.x > view.width * .6f -> 1
            else -> 0
        }
        if (side == 0 || !player.isCurrentMediaItemSeekable) {
            resetTaps()
            return view.performClick()
        }
        val timeout = ViewConfiguration.getDoubleTapTimeout().toLong()
        val continuing = side == tapSide && e.eventTime - lastTap <=
            (if (skippedMs > 0) 650L else timeout)
        lastTap = e.eventTime
        view.removeCallbacks(singleTap)
        if (!continuing) {
            tapSide = side
            skippedMs = 0
            view.postDelayed(singleTap, timeout)
            return true
        }
        val right = side > 0
        if (right) player.seekForward() else player.seekBack()
        skippedMs += if (right) player.seekForwardIncrement else player.seekBackIncrement
        val label = if (right) R.string.skip_forward else R.string.skip_back
        feedback(context.getString(label, skippedMs / 1000), right)
        return true
    }

    override fun onScroll(first: MotionEvent?, event: MotionEvent, dx: Float, dy: Float): Boolean {
        if (first == null || released) return false
        val distance = first.y - event.y
        if (vertical == null) {
            resetTaps()
            vertical = abs(distance) > abs(first.x - event.x) * 1.2f
            brightness = first.x < view.width / 2
            start = if (brightness) {
                window.attributes.screenBrightness.takeIf { it >= 0f }
                    ?: (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
            } else {
                maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
            }
        }
        if (vertical != true) return false
        val level = (start + distance / (view.height * .65f)).coerceIn(0f, 1f)
        val percent = if (brightness) {
            val value = level.coerceAtLeast(.02f)
            window.attributes = window.attributes.apply { screenBrightness = value }
            changedBrightness = true
            (value * 100).roundToInt()
        } else {
            val target = (level * maxVolume).roundToInt()
            if (!audio.isVolumeFixed && target != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                try {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                } catch (_: SecurityException) {
                    // System policy can restrict volume changes.
                    return false
                }
            }
            (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / maxVolume).roundToInt()
        }
        feedback(context.getString(if (brightness) R.string.brightness_level else R.string.volume_level, percent), !brightness)
        return true
    }

    private fun feedback(label: String, right: Boolean) {
        indicator.text = label
        indicator.translationY = -dp(62).toFloat()
        indicator.translationX = view.width * (if (right) .22f else -.22f)
        indicator.isVisible = true
        indicator.removeCallbacks(hide)
        indicator.postDelayed(hide, 800)
    }

    fun release() {
        released = true
        resetTaps()
        view.setOnTouchListener(null)
        indicator.removeCallbacks(hide)
        view.removeView(indicator)
        if (changedBrightness) window.attributes = window.attributes.apply { screenBrightness = originalBrightness }
    }
}
