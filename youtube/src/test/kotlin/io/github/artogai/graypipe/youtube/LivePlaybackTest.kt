package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.Extraction
import io.github.artogai.graypipe.core.OrderedPlaybackResolver
import io.github.artogai.graypipe.core.ProfileId
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.VideoExtractor
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

@Tag("live")
@EnabledIfSystemProperty(named = "graypipe.live", matches = "true")
class LivePlaybackTest {
    @Test
    fun readBothTracks() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val id = VideoId("arj7oStGLkU")
            val profile = YouTubeExtractor.visionOsDirect
            val resolver = OrderedPlaybackResolver(extractor, listOf(profile))
            val result = resolver.resolve(id, maxHeight = 1080)
            val source = assertIs<Extraction.Direct>(result, "Extraction returned $result")
            check(source.profile == profile && source.videoId == id)
            check(source.height in 1..1080)
            println("VisionOS Direct ${source.height}p")
            val media = OkHttpClient.Builder()
                .callTimeout(20, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .build()
            readTrack(media, source.audioUrl, source.headers, "audio")
            readTrack(media, source.videoUrl, source.headers, "video")
        } finally {
            extractor.close()
        }
    }

    private fun readTrack(client: OkHttpClient, url: String, headers: Map<String, String>, kind: String) {
        var status = 0
        try {
            val request = Request.Builder().url(url).apply {
                headers.forEach { (name, value) -> header(name, value) }
                header("Range", "bytes=0-16383")
                header("Accept-Encoding", "identity")
            }.build()
            client.newCall(request).execute().use { response ->
                status = response.code
                check(status == 206)
                check(response.header("Content-Range")?.startsWith("bytes 0-16383/") == true)
                check(response.body.contentType()?.type == kind)
                response.body.source().readFully(ByteArray(16384))
                println("$kind HTTP $status, 16384 bytes")
            }
        } catch (e: Exception) {
            // HTTP exceptions may include signed URLs.
            error("$kind failed, HTTP $status, ${e.javaClass.simpleName}")
        }
    }

    @Test
    fun readsHlsAfterSimulatedDirectFailure() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val id = VideoId("arj7oStGLkU")
            val simulated = mutableListOf<ProfileId>()
            val fallback = VideoExtractor { video, profile, height ->
                if (profile != YouTubeExtractor.iosProducerHls) {
                    simulated += profile
                    Extraction.Failure.NO_STREAM
                } else extractor.extract(video, profile, height)
            }
            val result = OrderedPlaybackResolver(fallback, YouTubeExtractor.playbackProfiles).resolve(id, 1080)
            val hls = assertIs<Extraction.Hls>(result, "HLS extraction returned $result")
            check(simulated == listOf(YouTubeExtractor.visionOsDirect, YouTubeExtractor.visionOsHls))
            check(hls.profile == YouTubeExtractor.iosProducerHls && hls.videoId == id)
            checkHls(hls)
        } finally {
            extractor.close()
        }
    }

    @Test
    fun readsVisionHlsForReportedVideo() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val id = VideoId("16MMUCSy2s0")
            val source = extractor.extract(id, YouTubeExtractor.visionOsHls, 1080)
            val hls = assertIs<Extraction.Hls>(source, "VisionOS HLS returned $source")
            check(!hls.live)
            checkHls(hls)
        } finally {
            extractor.close()
        }
    }

    @Test
    fun readsActiveBroadcastThroughResolver() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val id = VideoId(System.getProperty("graypipe.broadcast", "4xDzrJKXOOY"))
            val resolver = OrderedPlaybackResolver(extractor, YouTubeExtractor.playbackProfiles) { p, failure, ms ->
                println("profile=${p.value} outcome=${failure ?: "OK"} elapsedMs=$ms")
            }
            val result = resolver.resolve(id, 1080)
            val hls = assertIs<Extraction.Hls>(result, "Broadcast extraction returned $result")
            check(hls.live) { "Expected an active broadcast. Check the fixture ID." }
            checkHls(hls, live = true)
        } finally {
            extractor.close()
        }
    }

    private fun checkHls(source: Extraction.Hls, live: Boolean = false) {
        val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).followSslRedirects(false).build()
        var stage = "master"
        var status = 0
        fun read(url: String, segment: Boolean = false): List<String> {
            val request = Request.Builder().url(url).apply {
                source.headers.forEach { (name, value) -> header(name, value) }
            }.build()
            check(request.url.isHttps)
            return client.newCall(request).execute().use { response ->
                status = response.code
                check(response.isSuccessful)
                val body = response.body.source()
                if (segment) {
                    body.readFully(ByteArray(4096))
                    println("HLS $stage HTTP $status, 4096 bytes")
                    emptyList()
                } else {
                    check(!body.request(4_000_000))
                    body.readUtf8().lines().also { check(it.first() == "#EXTM3U") }
                }
            }
        }
        try {
            val master = read(source.manifestUrl)
            val variant = master.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF:") && "RESOLUTION=" in it }
            check(variant >= 0)
            val group = Regex("""AUDIO="([^"]+)"""").find(master[variant])?.groupValues?.get(1)
            val tracks = mutableListOf(master[variant + 1])
            if (group != null) {
                val audio = master.first { it.startsWith("#EXT-X-MEDIA:") && "GROUP-ID=\"$group\"" in it }
                Regex("""URI="([^"]+)"""").find(audio)?.let { tracks.add(it.groupValues[1]) }
            }
            for ((index, url) in tracks.withIndex()) {
                stage = "playlist $index"
                val playlist = read(url)
                if (live) check("#EXT-X-ENDLIST" !in playlist)
                val first = playlist.indexOfFirst { it.startsWith("#EXTINF:") }
                check(first >= 0)
                stage = "segment $index"
                read(playlist[first + 1], segment = true)
            }
        } catch (e: Exception) {
            error("HLS $stage failed, HTTP $status, ${e.javaClass.simpleName}")
        }
    }

    @Test
    fun alternateAudioIsReadable() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val tracks = extractor.audioTracks(VideoId("0e3GPea1Tyg"))
            println("Audio tracks: ${tracks.size}")
            check(tracks.size > 1)
            val track = tracks.firstOrNull { it.id.startsWith("ru.") } ?: tracks.first()
            readTrack(OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build(), track.url, track.headers, "audio")
        } finally {
            extractor.close()
        }
    }
}
