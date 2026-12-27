package io.github.artogai.graypipe.core

import kotlin.test.*

class QualityTest {
    @Test
    fun namesFramesAsYouTubeDoes() {
        val sizes = mapOf(
            (1920 to 1080) to 1080, (1920 to 1078) to 1080, (1920 to 804) to 1080, (1440 to 1080) to 1080,
            (1080 to 1920) to 1080, (480 to 854) to 480, (854 to 364) to 480, (2560 to 1072) to 1440, (256 to 144) to 144,
            // An unusual size keeps its own number.
            (320 to 180) to 180,
        )
        assertEquals(sizes, sizes.mapValues { (size, _) -> qualityStep(size.first, size.second) })
    }
}
