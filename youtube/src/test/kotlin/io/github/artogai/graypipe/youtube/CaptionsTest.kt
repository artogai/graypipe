package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class CaptionsTest {
    private val id = VideoId("rfscVS0vtbw")
    private fun response(tracks: String) = """{"videoDetails":{"videoId":"rfscVS0vtbw"},
        "captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[$tracks]}}}"""

    @Test
    fun findsAutomaticTrackAndLoadsOnlyOnDemand() = runBlocking {
        val body = response("""{"baseUrl":"https://www.youtube.com/api/timedtext?v=sample&fmt=srv3",
            "name":{"runs":[{"text":"English"}]},"languageCode":"en","kind":"asr","vssId":"a.en"}""")
        var requested: String? = null
        val track = assertNotNull(parseCaptionTracks(Json.parseToJsonElement(body).jsonObject, id) { requested = it; emptyList() }).single()
        assertTrue(track.automatic)
        assertEquals("English", track.label)
        assertNull(requested)
        assertNotNull(track.load())
        assertEquals("https://www.youtube.com/api/timedtext?v=sample&fmt=json3", requested)
    }

    @Test
    fun skipsForeignHostsAndWrongVideos() {
        val body = response("""{"baseUrl":"https://www.youtube.com.example.org/api/timedtext","languageCode":"en"}""")
        assertTrue(parseCaptionTracks(Json.parseToJsonElement(body).jsonObject, id) { null }!!.isEmpty())
        assertNull(parseCaptionTracks(Json.parseToJsonElement(body).jsonObject, VideoId("a1234567890")) { null })
    }

    @Test
    fun followsPositionAcrossGapsAndBackwardSeeks() {
        val cues = parseCaptions("""{"events":[{},
            {"tStartMs":2000,"dDurationMs":1200,"segs":[{"utf8":"second"}]},
            {"tStartMs":300,"dDurationMs":500,"segs":[{"utf8":"one "},{"utf8":"two"}]},
            {"tStartMs":400,"dDurationMs":100,"segs":[{"utf8":"\n"}]}]}""")
        assertEquals(2, cues.size)
        assertNull(cues.captionAt(299))
        assertEquals("one two", cues.captionAt(300)?.text)
        assertNull(cues.captionAt(800))
        assertEquals("second", cues.captionAt(2100)?.text)
        assertNull(cues.captionAt(3200))
        assertEquals("one two", cues.captionAt(500)?.text)
    }
}
