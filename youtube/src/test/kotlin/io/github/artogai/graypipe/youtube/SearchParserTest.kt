package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*

class SearchParserTest {
    private val channel = Channel("UCabcdefghijklmnopqrstuv", "Example")
    private val video = """{"videoRenderer":{"videoId":"abcdefghijk","title":{"runs":[{"text":"One"}]},
        "ownerText":{"runs":[{"text":"Example","navigationEndpoint":{"browseEndpoint":{"browseId":"${channel.id}"}}}]},
        "thumbnail":{"thumbnails":[{"url":"https://example.org/unsafe"}]},
        "thumbnailOverlays":[{"thumbnailOverlayTimeStatusRenderer":{"style":"LIVE"}}]}}"""
    private val rows = """{"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
        {"itemSectionRenderer":{"contents":[
            {"showingResultsForRenderer":{"correctedQuery":{"simpleText":"correct"}}},
            {"channelRenderer":{"channelId":"${channel.id}","title":{"simpleText":"Example"}}},
            {"shelfRenderer":{"contents":[$video]}},
            {"videoRenderer":{"videoId":"bad"}},$video,$video
        ]}},{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"two"}}}}
    ]}}}}}"""

    @Test
    fun preservesOrderingFiltersAndLiveIndicator() {
        val page = parseSearch(rows, Feed.Query("a"))
        assertEquals("two", page.next)
        assertEquals("correct", page.correction)
        assertEquals(listOf("Example","One"), page.items.map { it.title })
        val item = assertIs<SearchVideo>(page.items.last())
        assertEquals(channel, item.channel)
        assertTrue(item.live)
        assertNull(item.image)
        assertEquals(listOf(channel), parseSearch(rows, Feed.Query("a", SearchFilter.CHANNELS)).items)
        assertEquals(listOf(item), parseSearch(rows, Feed.Query("a", SearchFilter.VIDEOS)).items)
    }

    @Test
    fun readsGridContinuationWithoutPlaylists() {
        val data = """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
            {"richItemRenderer":{"content":{"lockupViewModel":{"contentId":"abcdefghijk",
                "contentType":"LOCKUP_CONTENT_TYPE_VIDEO","metadata":{"lockupMetadataViewModel":{"title":{"content":"Video"}}}}}}},
            {"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST"}}
        ]}}]}"""
        val item = assertIs<SearchVideo>(parseSearch(data, Feed.Uploads(channel)).items.single())
        assertEquals("Video", item.title)
        assertEquals(channel, item.channel)
    }

    @Test
    fun badEnvelopeIsNotEmptyResults() {
        assertFailsWith<SearchFailure> { parseSearch("{}", Feed.Query("a")) }
    }

    @Test
    fun suggestionsKeepOrderAndIgnoreInvalidRows() {
        assertEquals(listOf("книга","книги"), parseSuggestions("""["к",[["книга"],[],["книги"],["книга"],[" "]]]"""))
    }
}
