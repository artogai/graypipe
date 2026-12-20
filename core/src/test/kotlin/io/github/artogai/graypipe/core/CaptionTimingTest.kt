package io.github.artogai.graypipe.core

import kotlin.test.*

class CaptionTimingTest {
    private val cues = listOf(Caption(1_000, 3_000, "a"), Caption(2_000, 4_000, "b"), Caption(6_000, 7_000, "c"))

    @Test
    fun nextChangeIsTheEarlierOfCueEndAndNextStart() {
        assertEquals(1_000, cues.nextChange(0))
        assertEquals(2_000, cues.nextChange(1_000))
        assertEquals(4_000, cues.nextChange(2_500))
        assertEquals(6_000, cues.nextChange(4_000))
        assertEquals(7_000, cues.nextChange(6_500))
        assertNull(cues.nextChange(7_000))
        assertNull(emptyList<Caption>().nextChange(0))
    }
}
