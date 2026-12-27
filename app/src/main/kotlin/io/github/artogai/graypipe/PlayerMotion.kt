package io.github.artogai.graypipe

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

internal val miniHeight = 64.dp

@Stable
internal class PlayerMotion(initialMini: Boolean) {
    var progress by mutableFloatStateOf(if (initialMini) 1f else 0f)
        private set
    var dragging by mutableStateOf(false)
        private set
    var releaseCount by mutableIntStateOf(0)
        private set
    private var velocity = 0f

    suspend fun settle(mini: Boolean) {
        val target = if (mini) 1f else 0f
        val speed = velocity
        velocity = 0f
        if (target == progress) return
        animate(progress, target, initialVelocity = speed,
            animationSpec = spring(dampingRatio = 1f, stiffness = 900f, visibilityThreshold = .001f)
        ) { value, _ ->
            if (!dragging) progress = value.coerceIn(0f, 1f)
        }
        if (!dragging) progress = target
    }

    // Track in stationary parent coordinates so resizing the video cannot feed back into the drag.
    fun Modifier.playerDrags(enabled: Boolean, seeking: () -> Boolean, commit: (Boolean) -> Unit) = pointerInput(this@PlayerMotion, enabled) {
        if (!enabled) return@pointerInput
        val slop = viewConfiguration.touchSlop
        val bar = miniHeight.toPx()
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val travel = size.height - bar
                val top = progress * travel
                val height = (size.width * 9f / 16).coerceAtMost(size.height.toFloat())
                if (travel <= 0 || down.position.y !in top..(top + height + (bar - height) * progress))
                    return@awaitEachGesture
                val tracker = VelocityTracker()
                tracker.addPointerInputChange(down)
                var start = progress
                var offset = 0f
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                    val delta = change.position - down.position
                    tracker.addPointerInputChange(change)
                    if (!dragging) {
                        // The seek bar takes the finger on touch. Taking it back for a downward drift would cancel the seek.
                        if (seeking()) break
                        if (!change.pressed && abs(delta.y) <= slop) break
                        // Fingers often drift sideways first. Leave only clearly horizontal moves, such as scrubbing.
                        if (abs(delta.x) > slop && abs(delta.x) > 2 * abs(delta.y)) break
                        if (abs(delta.y) <= slop) continue
                        if ((progress == 0f && delta.y < 0) || (progress == 1f && delta.y > 0)) break
                        start = progress
                        offset = if (delta.y > 0) slop else -slop
                        dragging = true
                    }
                    change.consume()
                    progress = (start + (delta.y - offset) / travel).coerceIn(0f, 1f)
                    if (!change.pressed) {
                        // Follow the finger at release: a short flick is enough and a slow nudge springs back.
                        val speed = tracker.calculateVelocity().y
                        velocity = (speed / travel).coerceIn(-8f, 8f)
                        val target = when {
                            abs(speed) >= 200.dp.toPx() -> speed > 0
                            abs(delta.y) >= minOf(72.dp.toPx(), travel * .25f) -> delta.y > 0
                            else -> start >= .5f
                        }
                        commit(target)
                        break
                    }
                }
                if (dragging) releaseCount++
                dragging = false
            }
        } finally {
            dragging = false
        }
    }

    // The page slides down as one sheet until its top edge becomes the mini bar.
    // Keep Media3 and its surface at a fixed resolution. Only move the layer on each frame.
    fun Modifier.videoViewport(full: Boolean) = layout { measurable, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val videoHeight = if (full) h else (w * 9f / 16).roundToInt().coerceAtMost(h)
        val child = measurable.measure(Constraints.fixed(w, videoHeight))
        layout(w, h) {
            child.placeRelativeWithLayer(0, 0) { translationY = slide(h) * (if (full) 0f else progress) }
        }
    }

    /** Moves the page with the video, or with [bar] only its top edge, where the mini bar appears. */
    fun Modifier.slidingPage(bar: Boolean = false) = layout { measurable, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val child = measurable.measure(if (bar) Constraints.fixed(w, miniHeight.roundToPx()) else constraints)
        layout(w, h) {
            child.placeRelativeWithLayer(0, 0) { translationY = slide(h) * progress }
        }
    }

    private fun Density.slide(height: Int) = (height - miniHeight.toPx()).coerceAtLeast(0f)
}
