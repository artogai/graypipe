package io.github.artogai.graypipe.core

import kotlin.test.*
import kotlinx.coroutines.*

class SearchResultsTest {
    private val query = Feed.Query("example")
    private fun provider(fetch: suspend (String?) -> SearchPage) = object : SearchProvider {
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun page(feed: Feed, continuation: String?) = fetch(continuation)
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
}
