package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.PreviewFrame
import io.github.artogai.graypipe.core.VideoId
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.ResponseBody.Companion.toResponseBody

class StoryboardTest {
    private val base = "https://i.ytimg.com/sb/example/storyboard3_L\$L/\$N.jpg?source=test"
    private val overview = "48#27#100#10#10#0#default#sample"
    private val detail = "160#90#27#5#5#2000#M\$M#signature"

    @Test
    fun loadsOnlyRequestedSheetsAndPreservesLevelNumbers() = runBlocking {
        val urls = mutableListOf<String>()
        val board = assertNotNull(parseSpec("$base|$overview|bad|$detail|80#45#27#5#5#2000#M\$M#s", 100_000) {
            urls.add(it)
            byteArrayOf(1)
        })
        assertTrue(urls.isEmpty())
        val grid = board.detail
        assertEquals(160, grid.width)
        assertEquals(PreviewFrame(0, 0, 0), grid.frameAt(-5000))
        assertEquals(PreviewFrame(0, 4, 4), grid.frameAt(49_999))
        assertEquals(PreviewFrame(1, 0, 0), grid.frameAt(50_000))
        assertEquals(PreviewFrame(1, 1, 0), grid.frameAt(Long.MAX_VALUE))
        assertNull(grid.loadSheet(2))
        grid.loadSheet(1)
        assertEquals("https://i.ytimg.com/sb/example/storyboard3_L2/M1.jpg?source=test&sigh=signature", urls.single())
        assertEquals(PreviewFrame(0, 0, 5), board.overview?.frameAt(50_000))
    }

    @Test
    fun canUseOnlyTheOverview() {
        val board = assertNotNull(parseSpec("$base|$overview", 100_000) { null })
        assertSame(board.detail, board.overview)
        assertEquals(PreviewFrame(0, 9, 9), board.detail.frameAt(100_000))
        assertNull(parseSpec("$base|$overview", 0) { null })
    }

    @Test
    fun ignoresInvalidOrOversizedGridsAndForeignHosts() {
        for (spec in listOf(
            "$base|invalid", "$base|0#90#1#1#1#500#M#s", "$base|640#360#25#5#5#100#M#s",
            "$base|160#90#27#5#5#-1#M#s", "https://i.ytimg.com.example.org/|$detail",
            "http://i.ytimg.com/|$detail",
        )) assertNull(parseSpec(spec, 100_000) { error("Unexpected request") })
    }

    @Test
    fun ignoresMissingAndUnrelatedStoryboards() {
        val id = VideoId("a1234567890")
        val details = """{"videoId":"a1234567890","lengthSeconds":"100"}"""
        val body = """{"videoDetails":$details,"storyboards":{"playerStoryboardSpecRenderer":{"spec":"$base|$detail"}}}"""
        assertNotNull(parseStoryboard(Json.parseToJsonElement(body).jsonObject, id) { null })
        assertNull(parseStoryboard(Json.parseToJsonElement(body).jsonObject, VideoId("A1234567890")) { null })
        assertNull(parseStoryboard(Json.parseToJsonElement("""{"videoDetails":$details}""").jsonObject, id) { null })
    }

    @Test
    fun sheetDownloadsRejectMissingEmptyAndOversizedImages() = runBlocking {
        val bodies = mapOf("/ok" to (200 to ByteArray(10)), "/missing" to (404 to ByteArray(10)),
            "/huge" to (200 to ByteArray(21)), "/empty" to (200 to ByteArray(0)))
        val http = youtubeClient(okhttp3.ConnectionPool(), null) { chain ->
            val (code, body) = bodies.getValue(chain.request().url.encodedPath)
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code).message("x").body(body.toResponseBody()).build()
        }
        try {
            assertEquals(10, fetchImage(http, "https://i.ytimg.com/ok", maxBytes = 20)?.size)
            for (path in listOf("missing", "huge", "empty")) {
                assertNull(fetchImage(http, "https://i.ytimg.com/$path", maxBytes = 20), path)
            }
        } finally { http.close() }
    }
}
