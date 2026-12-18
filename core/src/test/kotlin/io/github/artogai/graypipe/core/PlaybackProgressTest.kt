package io.github.artogai.graypipe.core

import kotlin.test.*

class PlaybackProgressTest {
    @Test
    fun requiresContinuousLackOfProgress() {
        val progress = PlaybackProgress()
        assertFalse(progress.stalled(1000, 6000, true))
        assertFalse(progress.stalled(15999, 6000, true))
        assertTrue(progress.stalled(16000, 6000, true))
        assertFalse(progress.stalled(17000, 6100, true))
    }

    @Test
    fun pausesAndSeeksResetTheTimer() {
        val progress = PlaybackProgress()
        assertFalse(progress.stalled(0, 5000, true))
        assertFalse(progress.stalled(14000, 5000, false))
        assertFalse(progress.stalled(80000, 5000, true))
        assertFalse(progress.stalled(90000, 1000, true))
        assertFalse(progress.stalled(100000, 1000, true))
    }
}
