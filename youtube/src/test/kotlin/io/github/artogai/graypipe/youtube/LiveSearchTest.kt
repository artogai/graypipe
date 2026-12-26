package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class LiveSearchTest : LiveChecks() {
    @Test
    fun searchChannelPagesAndFeed() = runBlocking {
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
            // Atom gives exact dates. Without it the feed falls back to estimated dates and fails here.
            // An entry missing from the Videos tab adds a Live tab request.
            val subscription = Subscription(channel, 1, latest = Long.MAX_VALUE, reconciled = System.currentTimeMillis())
            val atom = extractor.subscriptions.load(subscription, emptyList(), emptySet()).videos
                .filter { it.exact }
            assertTrue(atom.isNotEmpty())
        } finally {
            extractor.close()
        }
    }
}
