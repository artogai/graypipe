package io.github.artogai.graypipe.core

/** One instance per player. Timestamps come from a monotonic clock. */
class PlaybackProgress {
    private var lastPosition: Long? = null
    private var since = 0L

    fun stalled(nowMs: Long, positionMs: Long, expectedToAdvance: Boolean): Boolean {
        if (!expectedToAdvance) {
            lastPosition = null
            return false
        }
        if (lastPosition != positionMs) {
            lastPosition = positionMs
            since = nowMs
        }
        return nowMs - since >= 15_000
    }
}
