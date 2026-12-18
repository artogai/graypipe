package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.StreamResolveException.Reason
import io.github.artogai.graypipe.core.Extraction
import io.github.artogai.graypipe.core.Extraction.Failure
import io.github.artogai.graypipe.core.VideoId
import java.io.IOException
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class YouTubeExtractorTest {
    private val id = VideoId("a1234567890")

    private fun stream(profile: String = "VISIONOS__nopo", video: String? = "https://example.org/video", mime: String? = null) =
        ExtractedStream(
            videoId = id.value, profileId = profile, clientName = "VISIONOS",
            audioUrl = "https://example.org/audio", videoUrl = video,
            headers = mapOf("User-Agent" to "private"), videoHeight = 720,
            availableVideoHeights = listOf(360, 720), itag = 140,
            requireBoundedRange = false, rangeChunkSizeBytes = 0,
            loudnessDb = null, expiresAt = null, contentLengthBytes = null,
            mimeType = mime, codecs = null, bitrate = null, sampleRate = null,
        )

    @Test
    fun mapsSeparateTracksWithoutLoggingSecrets() {
        val result = assertIs<Extraction.Direct>(stream().toDirect(id))
        assertEquals(YouTubeExtractor.visionOsDirect, result.profile)
        assertEquals(720, result.height)
        assertEquals(listOf(360, 720), result.availableHeights)
        assertEquals("private", result.headers["User-Agent"])
        assertTrue(result.audioUrl.endsWith("/audio"))
        assertTrue(result.videoUrl.endsWith("/video"))
        assertFalse(result.toString().contains("example.org"))
        assertFalse(result.toString().contains("private"))
    }

    @Test
    fun rejectsSilentFallbackAndMissingTracks() {
        assertEquals<Extraction>(Failure.PROFILE_MISMATCH, stream("VISIONOS_SABR__nopo").toDirect(id))
        assertEquals<Extraction>(Failure.NO_STREAM, stream(video = null).toDirect(id))
        assertEquals<Extraction>(Failure.NO_STREAM, stream().toDirect(VideoId("other")))
    }

    @Test
    fun translatesFailuresAndPropagatesCancellation() = runBlocking {
        assertEquals<Extraction>(Failure.NETWORK, attempt { throw IOException() })
        assertEquals<Extraction>(Failure.RESTRICTED, attempt {
            throw StreamResolveException(Reason.AGE_RESTRICTED, "private")
        })
        assertEquals<Extraction>(Failure.NO_STREAM, attempt {
            throw StreamResolveException(Reason.UNAVAILABLE, "private")
        })
        assertFailsWith<CancellationException> { attempt { throw CancellationException() } }
        Unit
    }

    @Test
    fun hlsRequiresMatchingProfileAndManifest() {
        val manifest = "https://example.org/audio"
        val mime = "application/x-mpegURL"
        val hls = stream("IOS_PRODUCER__nopo", manifest, mime).toHls(id)
        assertEquals(manifest, assertIs<Extraction.Hls>(hls).manifestUrl)
        assertFalse(hls.toString().contains("example.org"))
        assertEquals<Extraction>(Failure.PROFILE_MISMATCH, stream().toHls(id))
        assertEquals<Extraction>(Failure.NO_STREAM, stream("IOS_PRODUCER__nopo", manifest).toHls(id))
    }
}
