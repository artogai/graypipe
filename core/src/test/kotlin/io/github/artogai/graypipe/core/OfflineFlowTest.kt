package io.github.artogai.graypipe.core

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class OfflineFlowTest {
    @Test fun searchAndUploadsResolveToTheSameVideo() = runBlocking {
        val catalog = OfflineCatalog("asset:///player.mp4")
        val query = catalog.suggestions("orb").first()
        val results = SearchResults(Feed.Query(query))
        results.load(catalog)
        val owner = results.page!!.items.filterIsInstance<Channel>().single()
        val uploads = SearchResults(Feed.Uploads(owner))
        repeat(2) { uploads.load(catalog) }
        results.load(catalog)
        results.load(catalog)
        assertEquals(uploads.page!!.items, results.page!!.items.filterIsInstance<SearchVideo>())
        assertNull(results.page!!.next)
        val video = uploads.page!!.items.last() as SearchVideo
        val source = catalog.extract(video.id, ProfileId("local"), 720) as Extraction.Source
        assertEquals(video.title, source.title)
        assertEquals(owner.title, source.author)
    }
}
