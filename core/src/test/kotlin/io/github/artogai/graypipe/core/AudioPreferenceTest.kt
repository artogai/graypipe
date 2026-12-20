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

    private fun track(id: String, original: Boolean = false) =
        AudioTrack(id, id, "", null, emptyMap(), kotlin.time.Instant.DISTANT_FUTURE, original)

    // Android still reports Hebrew, Indonesian and Yiddish with their old codes; YouTube uses the new ones.
    @Test
    fun deviceLanguageMatchesDubsUnderTheirCurrentCodes() {
        val tracks = listOf(track("en.4", original = true), track("he.3"), track("id.3"), track("yi.3"))
        assertEquals("he.3", localDub(tracks, "iw")?.id)
        assertEquals("id.3", localDub(tracks, "in")?.id)
        assertEquals("yi.3", localDub(tracks, "ji")?.id)
        assertNull(localDub(tracks, "en"))
    }
}
