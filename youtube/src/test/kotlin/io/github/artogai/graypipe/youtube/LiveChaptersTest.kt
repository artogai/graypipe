package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.VideoId
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

@Tag("live")
@EnabledIfSystemProperty(named = "graypipe.live", matches = "true")
class LiveChaptersTest {
    @Test
    fun readsCaptions() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val tracks = checkNotNull(extractor.captions(VideoId("rfscVS0vtbw")))
            println("Caption tracks: " + tracks.map { it.label })
            val cues = checkNotNull(tracks.first().load())
            println("Caption count: " + cues.size)
            assertTrue(cues.isNotEmpty())
        } finally {
            extractor.close()
        }
    }

    @Test
    fun readsChapters() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val chapters = extractor.chapters(VideoId("rfscVS0vtbw"))
            println("Chapter count: ${chapters.size}")
            assertTrue(chapters.size > 1)
        } finally {
            extractor.close()
        }
    }

    @Test
    fun readsPreviewSheets() = runBlocking {
        val extractor = YouTubeExtractor()
        try {
            val storyboard = checkNotNull(extractor.storyboard(VideoId("rfscVS0vtbw")))
            val board = storyboard.detail
            storyboard.overview?.let {
                val overview = checkNotNull(it.loadSheet(0))
                check(overview.size > 1000)
                println("Overview: ${overview.size} bytes")
            }
            println("Preview size ${board.width}x${board.height}")
            for (index in listOf(0, board.frameAt(3600_000).sheet).distinct()) {
                val bytes = checkNotNull(board.loadSheet(index))
                check(bytes.size > 1000)
                println("Sheet $index: ${bytes.size} bytes")
            }
        } finally {
            extractor.close()
        }
    }
}
