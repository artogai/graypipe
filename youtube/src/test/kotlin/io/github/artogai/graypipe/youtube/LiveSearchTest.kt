package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class LiveSearchTest : LiveChecks() {
    @Test
    fun searchAndChannelPages() = runBlocking {
        val extractor = YouTubeExtractor(budget)
        try {
            val api = extractor.search
            assertTrue(api.suggestions("veritasi").isNotEmpty())
            val feed = Feed.Query("veritasium")
            val first = api.page(feed)
            println("First page: ${first.items.size}")
            val second = api.page(feed, assertNotNull(first.next))
            assertTrue(second.items.any { item -> first.items.none { it.key == item.key } })
            val video = first.items.filterIsInstance<SearchVideo>().first()
            assertNotNull(video.image)
            val channel = first.items.filterIsInstance<Channel>().firstOrNull() ?: assertNotNull(video.channel)
            val uploads = api.page(Feed.Uploads(channel))
            println("Uploads: ${uploads.items.size}")
            assertTrue(uploads.items.isNotEmpty())
            assertTrue(api.page(Feed.Uploads(channel), assertNotNull(uploads.next)).items.isNotEmpty())
        } finally {
            extractor.close()
        }
    }
}
