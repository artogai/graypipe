package io.github.artogai.graypipe

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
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
            animationSpec = spring(dampingRatio = 1f, stiffness = 420f, visibilityThreshold = .001f)
        ) { value, _ ->
            if (!dragging) progress = value.coerceIn(0f, 1f)
        }
        if (!dragging) progress = target
    }

    // Track in stationary parent coordinates so resizing the video cannot feed back into the drag.
    fun Modifier.playerDrags(enabled: Boolean, commit: (Boolean) -> Unit) = pointerInput(this@PlayerMotion, enabled) {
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
                tracker.addPosition(down.uptimeMillis, down.position)
                var start = progress
                var offset = 0f
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                    val delta = change.position - down.position
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (!dragging) {
                        if (!change.pressed && abs(delta.y) <= slop) break
                        if (abs(delta.x) > slop && abs(delta.x) >= abs(delta.y)) break
                        if (abs(delta.y) <= slop) continue
                        if ((progress == 0f && delta.y < 0) || (progress == 1f && delta.y > 0)) break
                        start = progress
                        offset = if (delta.y > 0) slop else -slop
                        dragging = true
                    }
                    change.consume()
                    progress = (start + (delta.y - offset) / travel).coerceIn(0f, 1f)
                    if (!change.pressed) {
                        val elapsed = (change.uptimeMillis - down.uptimeMillis).coerceAtLeast(1L)
                        val measured = tracker.calculateVelocity().y
                        val speed = if (elapsed < 220 && abs(measured) < 650.dp.toPx()) delta.y * 1000f / elapsed else measured
                        velocity = (speed / travel).coerceIn(-6f, 6f)
                        val threshold = minOf(150.dp.toPx(), travel * .4f)
                        val target = when {
                            abs(speed) >= 650.dp.toPx() -> speed > 0
                            abs(delta.y) >= threshold -> delta.y > 0
                            else -> progress >= .5f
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

    // Keep Media3 and its surface at a fixed resolution. Only transform the layer on each frame.
    fun Modifier.videoViewport(full: Boolean) = layout { measurable, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val videoHeight = if (full) h else (w * 9f / 16).roundToInt().coerceAtMost(h)
        val child = measurable.measure(Constraints.fixed(w, videoHeight))
        val miniScale = (104.dp.toPx() / w.coerceAtLeast(1)).coerceAtMost(1f)
        val travel = h - (miniHeight.toPx() + videoHeight * miniScale) / 2
        layout(w, h) {
            child.placeRelativeWithLayer(0, 0) {
                val p = if (full) 0f else progress
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = 1f - (1f - miniScale) * p
                scaleY = scaleX
                translationY = travel * p
            }
        }
    }
}
