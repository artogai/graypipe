package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.selectBestAudioFormat
import com.metrolist.innertubex.models.response.PlayerResponse.StreamingData.Format
import io.github.artogai.graypipe.core.VideoId
import kotlin.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class AudioTracksTest {
    private val id = VideoId("a1234567890")

    @Test
    fun choosesOneFormatPerTrackAndRejectsUntrustedUrls() {
        fun audio(host: String, language: String, rate: Int) = """{
            "itag":140,"mimeType":"audio/mp4","bitrate":$rate,
            "url":"https://$host/audio?token=private",
            "audioTrack":{"id":"$language","displayName":"$language"}
        }"""
        val json = """{
            "playabilityStatus":{"status":"OK"},
            "videoDetails":{"videoId":"${id.value}"},
            "streamingData":{"adaptiveFormats":[
                ${audio("test.googlevideo.com", "en", 50000)},
                ${audio("test.googlevideo.com", "en", 90000)},
                ${audio("example.org", "ru", 90000)}
            ]}
        }"""
        val tracks = parseAudioTracks(Json.parseToJsonElement(json).jsonObject, id)
        assertEquals("en", tracks.single().id)
        assertFalse(tracks.toString().contains("private"))
        assertTrue(parseAudioTracks(Json.parseToJsonElement(json).jsonObject, VideoId("other")).isEmpty())
    }

    @Test
    fun directSelectorPrefersOriginalOverHigherBitrateDefaultDub() {
        // YouTube xtags encode acont=original and acont=dubbed.
        val original = Format(
            mimeType = "audio/webm", bitrate = 96000, url = "https://example.org/original",
            xtags = "ChEKBWFjb250EghvcmlnaW5hbA",
            audioTrack = Format.AudioTrack(id = "en.1", audioIsDefault = false),
        )
        val dub = original.copy(
            bitrate = 160000, url = "https://example.org/dub", xtags = "Cg8KBWFjb250EgZkdWJiZWQ",
            audioTrack = Format.AudioTrack(id = "ru.2", audioIsDefault = true),
        )
        assertEquals(original, selectBestAudioFormat(listOf(dub, original), AudioQuality.HIGH))
    }
}
