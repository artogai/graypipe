package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.VideoId
import kotlin.test.*

class WatchInfoTest {
    private val id = VideoId("abcdefghijk")

    @Test
    fun readsWatchDetailsAndKeepsOnlyDistinctRelatedVideosInOrder() {
        val compact = """{"compactVideoRenderer":{"videoId":"abcdefghij2","title":{"simpleText":"Second"}}}"""
        val body = """{"contents":{"twoColumnWatchNextResults":{
          "results":{"results":{"contents":[
            {"videoPrimaryInfoRenderer":{"viewCount":{"videoViewCountRenderer":{
                "shortViewCount":{"simpleText":"2K views"},"viewCount":{"simpleText":"2,111 views"}}},
                "relativeDateText":{"simpleText":"2 days ago"},"dateText":{"simpleText":"Dec 1"}}},
            {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{
                "title":{"runs":[{"text":"Creator"}]},
                "navigationEndpoint":{"browseEndpoint":{"browseId":"UCabcdefghijklmnopqrstuv"}}}},
                "attributedDescription":{"content":"A description"}}}
          ]}},
          "secondaryResults":{"secondaryResults":{"results":[
            {"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"abcdefghij1",
              "metadata":{"lockupMetadataViewModel":{"title":{"content":"First"},
                "metadata":{"contentMetadataViewModel":{"metadataRows":[
                  {"metadataParts":[{"text":{"content":"Author"}}]},
                  {"metadataParts":[{"text":{"content":"3M"}},{"text":{"content":"1y ago"}}]}
                ]}}}}}},
            {"itemSectionRenderer":{"contents":[$compact]}},$compact,
            {"compactVideoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Self"}}},
            {"compactVideoRenderer":{"videoId":"abcdefghij3","upcomingEventData":{},"title":{"simpleText":"Soon"}}},
            {"adSlotRenderer":{}},{"continuationItemRenderer":{}}
          ]}}
        }}}"""
        val info = parseWatchInfo(body, id)
        assertEquals("Creator", info.channel?.title)
        assertEquals("A description", info.description)
        assertEquals("2K views", info.views)
        assertEquals("2,111 views", info.fullViews)
        assertEquals("2 days ago", info.date)
        assertEquals("Dec 1", info.fullDate)
        assertEquals(listOf("First", "Second", "Soon"), info.related.map { it.title })
        assertEquals(listOf(false, false, true), info.related.map { it.upcoming })
        assertEquals("Author", info.related.first().author)
        assertEquals("3M · 1y ago", info.related.first().detail)
    }

    @Test
    fun missingWatchColumnDoesNotLoseChapters() {
        val info = parseWatchInfo("""{"engagementPanels":[{"engagementPanelSectionListRenderer":{
            "panelIdentifier":"engagement-panel-macro-markers-description-chapters",
            "content":{"macroMarkersListRenderer":{"contents":[{"macroMarkersListItemRenderer":{
                "title":{"simpleText":"Intro"},"onTap":{"watchEndpoint":{"startTimeSeconds":0}}
            }}]}}}}]}""", id)
        assertEquals("Intro", info.chapters.single().title)
        assertTrue(info.related.isEmpty())
        assertNull(info.channel)
    }
}
