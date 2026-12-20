package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.VideoId
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class LiveChaptersTest : LiveChecks() {
    @Test
    fun readsPlayerMetadata() = runBlocking {
        val extractor = YouTubeExtractor(budget)
        try {
            val id = VideoId("rfscVS0vtbw")
            // All three consumers share the same cached player response.
            assertTrue(extractor.watchInfo(id)?.chapters.orEmpty().size > 1)
            val tracks = checkNotNull(extractor.captions(id))
            assertTrue(checkNotNull(tracks.first().load()).isNotEmpty())
            val board = checkNotNull(extractor.storyboard(id)).detail
            assertTrue(checkNotNull(board.loadSheet(0)).size > 1000)
        } finally {
            extractor.close()
        }
    }
}
