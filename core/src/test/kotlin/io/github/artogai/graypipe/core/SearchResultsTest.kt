package io.github.artogai.graypipe.core

import kotlin.test.*
import kotlinx.coroutines.*

class SearchResultsTest {
    private val query = Feed.Query("example")
    private fun provider(fetch: suspend (String?) -> SearchPage) = object : SearchProvider {
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun page(feed: Feed, continuation: String?) = fetch(continuation)
    }

    // Pairs of an Atom count and the text on the channel page.
    @Test
    fun shortensViewsLikeYouTube() {
        for ((exact, short) in listOf("999" to "999", "1000" to "1K", "1061915" to "1M", "1697407" to "1.6M",
            "976843" to "976K", "11387273" to "11M", "153140750" to "153M", "2000000000" to "2B"))
            assertEquals("$short views", shortViews("$exact views"))
        assertEquals("77K views · 1 day ago", shortViews("77K views · 1 day ago"))
    }

    @Test
    fun shortensViewsInRussian() {
        for ((exact, short) in listOf("0" to "0 просмотров", "1" to "1 просмотр", "3" to "3 просмотра", "12" to "12 просмотров",
            "121" to "121 просмотр", "1000" to "1 тыс. просмотров", "1290" to "1,2 тыс. просмотров",
            "385123" to "385 тыс. просмотров", "8463000" to "8,4 млн просмотров", "2000000000" to "2 млрд просмотров"))
            assertEquals(short, shortViews("$exact views", russian = true))
        assertEquals("13 тыс. просмотров", shortViews("13 тыс. просмотров", russian = true))
    }

    @Test
    fun retriesKeepTheCursorAndRepeatedTokensStop() = runBlocking {
        val a = Channel("a","one")
        val b = Channel("b","two")
        val list = SearchResults(query)
        list.load(provider { SearchPage(listOf(b), "page", "example") })
        assertFailsWith<SearchFailure> { list.load(provider { throw SearchFailure(SearchProblem.NETWORK) }) }
        list.load(provider { token ->
            assertEquals("page", token)
            SearchPage(listOf(b, a), token)
        })
        list.load(provider { error("loop") })
        assertEquals(SearchPage(listOf(b, a), null, "example"), list.page)
    }

    @Test
    fun cancelledResponsesNeverReplaceResults() = runBlocking {
        val list = SearchResults(query)
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            list.load(provider {
                try { awaitCancellation() } catch (_: CancellationException) { SearchPage(emptyList(), null) }
            })
        }
        list.load(provider { error("duplicate request") })
        request.cancelAndJoin()
        assertNull(list.page)
        list.load(provider { SearchPage(emptyList(), null) })
        assertNotNull(list.page)
        Unit
    }

    @Test
    fun linksStayOutOfSuggestions() {
        assertTrue(looksLikeLink(" https://youtu.be/example"))
        assertTrue(looksLikeLink("m.youtube.com/watch?v="))
        assertFalse(looksLikeLink("youtube tutorials"))
    }

    @Test
    fun firstPageNamesAChannelOpenedByALink() = runBlocking {
        val asked = mutableListOf<Feed>()
        val api = object : SearchProvider {
            override suspend fun suggestions(query: String) = emptyList<String>()
            override suspend fun page(feed: Feed, continuation: String?): SearchPage {
                asked += feed
                return SearchPage(emptyList(), "older", owner = Channel("space", "Space", "avatar").takeIf { continuation == null })
            }
        }
        for ((known, name) in listOf("" to "Space", "@space" to "Space", "Space Lab" to "Space Lab")) {
            val list = SearchResults(Feed.Uploads(Channel("space", known), ChannelTab.LIVE))
            repeat(2) { list.load(api) }
            assertEquals(name, (asked.last() as Feed.Uploads).channel.title)
        }
    }

    @Test
    fun channelContinuationUsesDiscoveredTabAndRetainsMenu() = runBlocking {
        val channel = Channel("radio", "Radio")
        val menu = listOf(ChannelTab.LIVE, ChannelTab.SHORTS)
        val requests = mutableListOf<Pair<Feed, String?>>()
        val api = object : SearchProvider {
            override suspend fun suggestions(query: String) = emptyList<String>()
            override suspend fun page(feed: Feed, continuation: String?): SearchPage {
                requests += feed to continuation
                return if (continuation == null) SearchPage(emptyList(), "older", channelTabs = menu)
                else SearchPage(emptyList(), null)
            }
        }
        val streams = SearchResults(Feed.Uploads(channel))
        val shorts = SearchResults(Feed.Uploads(channel, ChannelTab.SHORTS))
        streams.load(api)
        shorts.load(api)
        streams.load(api)
        shorts.load(api)
        assertEquals(listOf(null, ChannelTab.SHORTS, ChannelTab.LIVE, ChannelTab.SHORTS),
            requests.map { (it.first as Feed.Uploads).tab })
        assertEquals(listOf(null, null, "older", "older"), requests.map { it.second })
        assertEquals(menu, streams.page?.channelTabs)
    }
}
