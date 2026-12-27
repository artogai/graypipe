package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.StreamDiagnostics
import com.metrolist.innertubex.extraction.StreamAttemptDiagnostic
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

    private fun stream(
        profile: String = "VISIONOS__nopo", video: String? = "https://example.org/video",
        mime: String? = null, audio: String = "https://example.org/audio", itag: Int = 140,
    ) =
        ExtractedStream(
            videoId = id.value, profileId = profile, clientName = "VISIONOS",
            audioUrl = audio, videoUrl = video,
            headers = mapOf("User-Agent" to "private"), videoWidth = 1280, videoHeight = 720,
            availableVideoHeights = listOf(360, 720), itag = itag,
            requireBoundedRange = false, rangeChunkSizeBytes = 0,
            loudnessDb = null, expiresAt = null, contentLengthBytes = null,
            mimeType = mime, codecs = null, bitrate = null, sampleRate = null,
        )

    @Test
    fun requiresMatchingSamsungProfile() {
        val profile = YouTubeExtractor.samsungDirect
        assertEquals<Extraction>(Failure.PROFILE_MISMATCH, stream().toDirect(id, profile))
        val source = stream("TVHTML5_SAMSUNG__nopo").toDirect(id, profile)
        assertEquals(profile, assertIs<Extraction.Direct>(source).profile)
    }

    @Test
    fun combinedRequiresTrustedVideoWithAudioAndMatchingId() {
        fun combined(host: String = "r1.googlevideo.com", tag: Int = 18, type: String = "video/mp4") =
            stream("IOS_PRODUCER__nopo", null, type, "https://$host/media?private", tag)
        val result = assertIs<Extraction.Combined>(combined().toCombined(id))
        assertFalse(result.toString().contains("private"))
        assertEquals<Extraction>(Failure.NO_STREAM, combined("googlevideo.com.example.org").toCombined(id))
        assertEquals<Extraction>(Failure.NO_STREAM, combined(tag = 140).toCombined(id))
        assertEquals<Extraction>(Failure.NO_STREAM, combined(type = "audio/mp4").toCombined(id))
        assertEquals<Extraction>(Failure.NO_STREAM, combined().toCombined(VideoId("other")))
        assertEquals<Extraction>(Failure.PROFILE_MISMATCH, stream().toCombined(id))
    }

    @Test
    fun rejectsSegmentedLiveTracksAsFiles() {
        for (marker in listOf("source=yt_live_broadcast", "live=1")) {
            val result = stream(video = "https://example.org/video?$marker").toDirect(id)
            assertEquals<Extraction>(Failure.NO_STREAM, result)
        }
        assertIs<Extraction.Direct>(stream(video = "https://example.org/video?live=0").toDirect(id))
    }

    @Test
    fun validatesManifestAndDistinguishesLiveFromArchivedStreams() {
        val body = """{
            "playabilityStatus":{"status":"OK"},
            "videoDetails":{"videoId":"${id.value}","isLiveContent":true,"isLive":true},
            "streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/private","expiresInSeconds":"600"}
        }"""
        val live = assertIs<Extraction.Hls>(visionManifest(body, id))
        assertTrue(live.live)
        assertNotNull(live.expiresAt)
        assertFalse(live.toString().contains("private"))
        val archived = body.replace(""""isLive":true""", """"isLive":false""")
        assertFalse(assertIs<Extraction.Hls>(visionManifest(archived, id)).live)
        assertEquals<Extraction>(Failure.NO_STREAM, visionManifest(body, VideoId("other")))
        assertEquals<Extraction>(Failure.RESTRICTED, visionManifest(body.replace("OK", "LOGIN_REQUIRED"), id))
        assertEquals<Extraction>(Failure.UPCOMING, visionManifest(body.replace("OK", "LIVE_STREAM_OFFLINE"), id))
        for (url in listOf("http://manifest.googlevideo.com", "https://googlevideo.com.evil.org",
            "https://manifest.googlevideo.com:8080", "https://user@manifest.googlevideo.com")) {
            assertEquals<Extraction>(Failure.NO_STREAM, visionManifest(body.replace("https://manifest.googlevideo.com", url), id))
        }
    }

    // The answers of December 2026.
    @Test
    fun readsWhyYouTubeRefuses() {
        fun refusal(status: String) = parseRefusal("""{"playabilityStatus":{$status}}""")
        assertEquals("This video is available to this channel's members", refusal(
            """"status":"UNPLAYABLE","reason":"This video is available to this channel's members""""))
        assertEquals("This is a private video.", refusal(
            """"status":"UNPLAYABLE","reason":"This video is unavailable","messages":["This is a private video."]"""))
        assertNull(refusal(""""status":"ERROR","reason":"This video is unavailable""""))
        assertNull(refusal(""""status":"OK""""))
        assertNull(parseRefusal("{}"))
    }

    @Test
    fun mapsSeparateTracksWithoutLoggingSecrets() {
        val result = assertIs<Extraction.Direct>(stream().toDirect(id))
        assertEquals(YouTubeExtractor.visionOsDirect, result.profile)
        assertEquals(1280 to 720, result.width to result.height)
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
            throw StreamResolveException(Reason.UNAVAILABLE, "not available on this app")
        })
        assertEquals<Extraction>(Failure.NO_STREAM, attempt {
            throw StreamResolveException(Reason.NO_PLAYABLE_STREAM, "formats")
        })
        // A scheduled or finished stream is offline for every client, so fallback is pointless.
        assertEquals<Extraction>(Failure.UPCOMING, attempt {
            throw StreamResolveException(Reason.UNAVAILABLE, "offline", diagnostics = StreamDiagnostics(
                listOf(StreamAttemptDiagnostic("VISIONOS", null, "ua", "playability:LIVE_STREAM_OFFLINE")), false))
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

    // A new visitor answers a bot check. It cannot lift an age gate, so asking again only costs a request.
    @Test
    fun onlyBotChecksAskForAFreshVisitor() {
        fun body(status: String, reason: String) = """{"playabilityStatus":{"status":"$status","reason":"$reason"}}"""
        assertTrue(asksForFreshVisitor(body("LOGIN_REQUIRED", "Sign in to confirm you’re not a bot")))
        assertFalse(asksForFreshVisitor(body("LOGIN_REQUIRED", "Sign in to confirm your age")))
        assertFalse(asksForFreshVisitor(body("OK", "not a bot")))
        assertFalse(asksForFreshVisitor("not json"))
    }
}
