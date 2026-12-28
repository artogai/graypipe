package io.github.artogai.graypipe.youtube

import com.sun.net.httpserver.HttpServer
import io.github.artogai.graypipe.core.*
import java.net.InetSocketAddress
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class DownloadsTest {
    private val id = VideoId("a1234567890")

    private fun format(
        itag: Int, mime: String, bitrate: Int, width: Int = 0, height: Int = 0, more: String = "",
        host: String = "rr1.googlevideo.com",
    ) = """{"itag":$itag,"url":"https://$host/videoplayback?itag=$itag","mimeType":"${mime.replace("\"", "\\\"")}",
        "bitrate":$bitrate,"contentLength":"${itag * 1000}"${if (width > 0) ""","width":$width,"height":$height""" else ""}$more}"""

    private fun parse(vararg formats: String, av1: Boolean = true, status: String = "OK") = parseDownloads(Json.parseToJsonElement(
        """{"playabilityStatus":{"status":"$status"},"videoDetails":{"videoId":"${id.value}","title":"Orbit"},
        "streamingData":{"expiresInSeconds":"21540","adaptiveFormats":[${formats.joinToString(",")}]}}""").jsonObject, id, av1)

    // The kinds that YouTube offered for a 4K video in December 2026.
    private val usual = arrayOf(
        format(313, "video/webm; codecs=\"vp9\"", 18_076_636, 3840, 2160),
        format(401, "video/mp4; codecs=\"av01.0.12M.08\"", 17_400_774, 3840, 2160),
        format(271, "video/webm; codecs=\"vp9\"", 8_978_328, 2560, 1440),
        format(137, "video/mp4; codecs=\"avc1.640028\"", 4_334_157, 1920, 1080),
        format(248, "video/webm; codecs=\"vp9\"", 1_549_172, 1920, 1080),
        format(399, "video/mp4; codecs=\"av01.0.08M.08\"", 1_594_543, 1920, 1080),
        format(136, "video/mp4; codecs=\"avc1.4D401F\"", 1_058_310, 1280, 720),
        format(298, "video/mp4; codecs=\"avc1.4D4020\"", 3_489_032, 1280, 720),
        format(139, "audio/mp4; codecs=\"mp4a.40.5\"", 50_152),
        format(140, "audio/mp4; codecs=\"mp4a.40.2\"", 130_677),
        format(249, "audio/webm; codecs=\"opus\"", 49_496),
        format(251, "audio/webm; codecs=\"opus\"", 136_544),
        format(251, "audio/webm; codecs=\"opus\"", 136_999, more = ""","isDrc":true"""),
    )

    private fun DownloadOption.text() = "$quality $type ${video?.itag}+${audio.itag} $kbps"

    @Test
    fun prefersFilesThatPlayEverywhere() {
        val options = assertNotNull(parse(*usual))
        assertEquals("Orbit", options.title)
        // Only VP9 exists at 1440p, so its sound is Opus.
        assertEquals(listOf("2160 MP4 401+140 131", "1440 WEBM 271+251 137", "1080 MP4 137+140 131", "720 MP4 298+140 131"),
            options.videos.map { it.text() })
        assertEquals(541_000, options.videos.first().bytes)
        assertEquals(listOf("null M4A null+140 131", "null M4A null+139 50", "null OGG null+251 137", "null OGG null+249 49"),
            options.sounds.map { it.text() })
    }

    @Test
    fun withoutAv1HighQualitiesComeInWebm() {
        assertEquals("2160 WEBM 313+251 137", parse(*usual, av1 = false)!!.videos.first().text())
    }

    @Test
    fun takesTheOriginalSoundAndLeavesOutHdrAndForeignHosts() {
        fun track(id: String, original: Boolean) =
            ""","audioTrack":{"id":"$id","displayName":"${if (original) "English original" else "Spanish"}","audioIsDefault":$original}"""
        val options = assertNotNull(parse(
            format(700, "video/mp4; codecs=\"av01.0.12M.10.0.110.09.16.09.0\"", 9_000_000, 2560, 1440),
            format(336, "video/webm; codecs=\"vp09.02.51.10.01.09.16.09.00\"", 9_000_000, 2560, 1440),
            format(134, "video/mp4; codecs=\"avc1.4D401E\"", 400_000, 360, 640),
            format(135, "video/mp4; codecs=\"avc1.4D401E\"", 700_000, 854, 480, host = "video.example"),
            format(140, "audio/mp4; codecs=\"mp4a.40.2\"", 140_000, more = track("es.3", false)),
            format(140, "audio/mp4; codecs=\"mp4a.40.2\"", 130_000, more = track("en.4", true)),
        ))
        assertEquals(listOf("360 MP4 134+140 130"), options.videos.map { it.text() })
        assertEquals(listOf(130), options.sounds.map { it.kbps })
        assertNull(parse(*usual, status = "LOGIN_REQUIRED"))
    }

    @Test
    fun readsOneRangeAndTellsARefusalFromABadConnection() = runBlocking {
        val body = ByteArray(5_000) { it.toByte() }
        var status = 206
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { call ->
            val (from, to) = call.requestHeaders.getFirst("Range").removePrefix("bytes=").split("-").map { it.toInt() }
            val part = if (status == 206) body.copyOfRange(from, minOf(to + 1, body.size)) else ByteArray(0)
            call.sendResponseHeaders(status, if (part.isEmpty()) -1 else part.size.toLong())
            call.responseBody.use { it.write(part) }
        }
        server.start()
        val http = youtubeClient(okhttp3.ConnectionPool(), null, null)
        suspend fun read(from: Long, length: Int) =
            readRange(http, MediaFile(140, "http://127.0.0.1:${server.address.port}/", 5_000), from, length)
        suspend fun problem() = assertFailsWith<DownloadFailure> { read(0, 10) }.problem
        try {
            assertContentEquals(body.copyOfRange(1_000, 3_000), read(1_000, 2_000))
            assertEquals(DownloadProblem.CONNECTION, assertFailsWith<DownloadFailure> { read(4_000, 2_000) }.problem, "Cut short")
            status = 403
            assertEquals(DownloadProblem.ACCESS, problem())
            assertEquals(403, assertFailsWith<DownloadFailure> { read(0, 10) }.status)
            status = 503
            assertEquals(DownloadProblem.CONNECTION, problem())
            server.stop(0)
            assertEquals(DownloadProblem.CONNECTION, problem())
        } finally {
            server.stop(0)
            http.close()
        }
    }
}
