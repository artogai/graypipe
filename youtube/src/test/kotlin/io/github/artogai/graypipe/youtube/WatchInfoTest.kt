package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*

class WatchInfoTest {
    private val id = VideoId("abcdefghijk")

    // The shape of a response from December 2026. The time is missing at 0:00, and a site goes through a redirect.
    @Test
    fun readsTheLinksOfTheDescription() {
        val text = "0:00 Start \uD83D\uDE80 1:07 Orbit, see Part 2, @space and example.org #rockets"
        fun run(part: String, command: String) = """{"startIndex":${text.indexOf(part)},"length":${part.length},
            "onTap":{"innertubeCommand":{$command}}}"""
        val runs = listOf(
            run("0:00", """"watchEndpoint":{"videoId":"abcdefghijk","continuePlayback":true}"""),
            run("1:07", """"watchEndpoint":{"videoId":"abcdefghijk","startTimeSeconds":67}"""),
            run("Part 2", """"watchEndpoint":{"videoId":"abcdefghij2","startTimeSeconds":0}"""),
            run("@space", """"browseEndpoint":{"browseId":"UCabcdefghijklmnopqrstuv"}"""),
            run("example.org", """"urlEndpoint":{"url":"https://www.youtube.com/redirect?event=video_description&q=https%3A%2F%2Fexample.org%2Fa"}"""),
            run("#rockets", """"browseEndpoint":{"browseId":"FEhashtag"}"""),
        )
        val info = parseWatchInfo("""{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
            {"videoSecondaryInfoRenderer":{"attributedDescription":{"content":"$text","commandRuns":$runs}}}]}}}}}""", id)
        assertEquals(text, info.description)
        assertEquals(listOf(
            "0:00" to TextTarget.Watch(id, 0), "1:07" to TextTarget.Watch(id, 67),
            "Part 2" to TextTarget.Watch(VideoId("abcdefghij2"), 0),
            "@space" to TextTarget.Author(Channel("UCabcdefghijklmnopqrstuv", "@space")),
            "example.org" to TextTarget.Web("https://example.org/a"),
        ), info.links.map { text.substring(it.start, it.end) to it.target })
    }

    // YouTube replaces the text of these links with a name between spaces that do not break.
    @Test
    fun readsPlaylistsAndChannelNamesOfTheDescription() {
        val nb = "\u00a0"
        val parts = listOf("$nb$nb•${nb}Course$nb$nb", "$nb$nb•${nb}Lesson$nb$nb", "$nb$nb•${nb}Mix$nb$nb", "$nb$nb/$nb@space$nb$nb", "\u202a@orbit\u202c")
        val list = "PLabcdefghij1234"
        val commands = listOf(
            """"browseEndpoint":{"browseId":"VL$list"}""",
            """"watchEndpoint":{"videoId":"abcdefghij2","playlistId":"$list"}""",
            """"watchEndpoint":{"videoId":"abcdefghij2","playlistId":"RDabcdefghij2"}""",
            """"browseEndpoint":{"browseId":"UCabcdefghijklmnopqrstuv"}""",
            """"browseEndpoint":{"browseId":"UCabcdefghijklmnopqrstuv"}""",
        )
        val text = parts.joinToString("")
        val runs = parts.zip(commands) { part, command ->
            """{"startIndex":${text.indexOf(part)},"length":${part.length},"onTap":{"innertubeCommand":{$command}}}"""
        }
        val info = parseWatchInfo("""{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
            {"videoSecondaryInfoRenderer":{"attributedDescription":{"content":"$text","commandRuns":$runs}}}]}}}}}""", id)
        val video = VideoId("abcdefghij2")
        assertEquals(listOf(
            TextTarget.Web("https://www.youtube.com/playlist?list=$list"),
            TextTarget.Watch(video, null, list), TextTarget.Watch(video, null),
            TextTarget.Author(Channel("UCabcdefghijklmnopqrstuv", "@space")), TextTarget.Author(Channel("UCabcdefghijklmnopqrstuv", "@orbit")),
        ), info.links.map { it.target })
    }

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

    // A video of several channels has a dialog that lists them in place of the owner.
    @Test
    fun collaborationBelongsToItsFirstChannel() {
        fun row(name: String, id: String) = """{"listItemViewModel":{"title":{"content":"$name","commandRuns":[{"onTap":
            {"innertubeCommand":{"browseEndpoint":{"browseId":"$id"}}}}]},"leadingAccessory":{"avatarViewModel":
            {"image":{"sources":[{"url":"https://yt3.ggpht.com/$name","width":88}]}}}}}"""
        val info = parseWatchInfo("""{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
            {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"attributedTitle":{"content":"Orbit and Comet"},
            "navigationEndpoint":{"showDialogCommand":{"panelLoadingStrategy":{"inlineContent":{"dialogViewModel":{"customContent":
            {"listViewModel":{"listItems":[${row("Orbit", "UC1234567890123456789012")},${row("Comet", "UC2234567890123456789012")}]}}}}}}}
            }}}}]}}}}}""", VideoId("abcdefghijk"))
        assertEquals(Channel("UC1234567890123456789012", "Orbit", "https://yt3.ggpht.com/Orbit"), info.channel)
    }

    // The app only shows these texts, so any language works. Lengths and marks must not depend on it.
    @Test
    fun readsTheWatchPageInRussian() {
        val info = parseWatchInfo("""{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
            {"videoPrimaryInfoRenderer":{"viewCount":{"videoViewCountRenderer":{"viewCount":{"simpleText":"66\u00a0402 просмотра"}}},
            "relativeDateText":{"simpleText":"12 часов назад"},"dateText":{"simpleText":"27 дек. 2026 г."}}}]}},
            "secondaryResults":{"secondaryResults":{"results":[{"lockupViewModel":{"contentId":"12345678901",
            "contentType":"LOCKUP_CONTENT_TYPE_VIDEO","metadata":{"lockupMetadataViewModel":{"title":{"content":"Полёт"},
            "metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Орбита"}}]},
            {"metadataParts":[{"text":{"content":"38 тыс."}},{"text":{"content":"5 ч назад"}}]}]}}}},
            "contentImage":{"thumbnailViewModel":{"overlays":[{"thumbnailBottomOverlayViewModel":{"badges":[
            {"thumbnailBadgeViewModel":{"text":"12:34","badgeStyle":"THUMBNAIL_OVERLAY_BADGE_STYLE_DEFAULT"}}]}}]}}}}]}}}}}""", VideoId("abcdefghijk"))
        assertEquals(listOf("66\u00a0402 просмотра", "12 часов назад", "27 дек. 2026 г."), listOf(info.views, info.date, info.fullDate))
        val row = info.related.single()
        assertEquals(listOf("Полёт", "Орбита", "12:34", "38 тыс. · 5 ч назад"), listOf(row.title, row.author, row.duration, row.detail))
        assertFalse(row.upcoming)
    }
}
