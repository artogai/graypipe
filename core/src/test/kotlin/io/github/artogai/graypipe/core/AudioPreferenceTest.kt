package io.github.artogai.graypipe.core

import kotlin.test.*

class AudioPreferenceTest {
    private val unknown = AudioRendition(original = false, dubbed = false, main = false, default = false)
    private val dub = unknown.copy(dubbed = true, default = true)
    private val original = unknown.copy(original = true)

    @Test
    fun originalWinsOverDefaultDubInEitherOrder() {
        assertEquals(1, preferredRendition(listOf(dub, original)))
        assertEquals(0, preferredRendition(listOf(original, dub)))
    }

    @Test
    fun fallbackIsDeterministicWithoutLanguageMatching() {
        assertEquals(1, preferredRendition(listOf(dub, unknown)))
        assertEquals(1, preferredRendition(listOf(unknown, unknown.copy(default = true))))
        assertEquals(0, preferredRendition(listOf(unknown, unknown)))
        assertNull(preferredRendition(emptyList()))
    }
}
