package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*

class ChannelTabsTest {
    private val owner = Channel("UCabcdefghijklmnopqrstuv", "Space")
    private val uploads = Feed.Uploads(owner)
    private val live = uploads.copy(tab = ChannelTab.LIVE)
    private val shorts = uploads.copy(tab = ChannelTab.SHORTS)

    private fun tab(path: String, content: String? = null): String {
        val grid = content?.let { ""","selected":true,"content":{"richGridRenderer":{"contents":[$it]}}""" }.orEmpty()
        return """{"tabRenderer":{"title":"Localized","endpoint":{"commandMetadata":{
            "webCommandMetadata":{"url":"/@space/$path"}}}$grid}}"""
    }

    private fun menu(vararg tabs: String) =
        """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[${tabs.joinToString()}]}}}"""

    @Test fun discoversTabsByEndpointInAppOrderAndReusesVideoGrid() {
        val video = """{"videoRenderer":{"videoId":"12345678901","title":{"simpleText":"Flight"}}}"""
        val page = parseSearch(menu(tab("featured"), tab("shorts"), tab("videos", video),
            tab("streams"), tab("playlists")), uploads)
        assertEquals(ChannelTab.entries, page.channelTabs)
        assertEquals("Flight", page.items.single().title)
    }

    @Test fun namesAChannelOpenedByALink() {
        val video = """{"videoRenderer":{"videoId":"12345678901","title":{"simpleText":"Flight"}}}"""
        val body = menu(tab("videos", video)).dropLast(1) + ""","metadata":{"channelMetadataRenderer":{"title":"Space",
            "avatar":{"thumbnails":[{"url":"https://yt3.googleusercontent.com/a","width":900}]}}}}"""
        val page = parseSearch(body, Feed.Uploads(owner.copy(title = "")))
        assertEquals("Space", page.owner?.title)
        assertNotNull(page.owner?.image)
        assertEquals("Space", (page.items.single() as SearchVideo).author)
        assertEquals("Mine", (parseSearch(body, Feed.Uploads(owner.copy(title = "Mine"))).items.single() as SearchVideo).author)
    }

    @Test fun missingVideosDoesNotMistakeAnotherGridForUploads() {
        val response = menu(tab("featured"), tab("streams",
            """{"videoRenderer":{"videoId":"12345678901","title":{"simpleText":"Spacewalk"}}}"""))
        val first = parseSearch(response, uploads)
        assertEquals(listOf(ChannelTab.LIVE), first.channelTabs)
        assertEquals("Spacewalk", first.items.single().title)
        assertTrue(parseSearch(response, uploads.copy(tab = ChannelTab.VIDEOS)).items.isEmpty())
        assertEquals("Spacewalk", parseSearch(response, live).items.single().title)
    }

    @Test fun ignoresHomeShelvesWhenNoVideoTabsExist() {
        val response = menu(tab("featured", """{"videoRenderer":{"videoId":"12345678901","title":{"simpleText":"Other"}}}"""), tab("playlists"))
        val page = parseSearch(response, uploads)
        assertEquals(listOf(ChannelTab.PLAYLISTS), page.channelTabs)
        assertTrue(page.items.isEmpty())
    }

    // Announcements stay in the list, marked, so a setting can show them.
    @Test fun marksAnnouncementsAndKeepsLiveAndReplay() {
        fun card(id: String, text: String, style: String) = """{"lockupViewModel":{
            "contentId":"$id","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
            "metadata":{"lockupMetadataViewModel":{"title":{"content":"Example"}}},
            "contentImage":{"thumbnailViewModel":{"overlays":[{"thumbnailBottomOverlayViewModel":{
            "badges":[{"thumbnailBadgeViewModel":{"text":"$text","badgeStyle":"THUMBNAIL_OVERLAY_BADGE_STYLE_$style"}}]}}]}}}}"""
        val items = listOf(
            card("abcdefghijk", "Скоро", "DEFAULT"), card("12345678901", "LIVE", "LIVE"),
            card("12345678902", "1:02:00", "DEFAULT"),
            """{"videoRenderer":{"videoId":"abcdefghijl","title":{"simpleText":"Soon"},"upcomingEventData":{}}}""",
        )
        val videos = parseSearch(menu(tab("streams", items.joinToString())), live).items.filterIsInstance<SearchVideo>()
        assertEquals(listOf(true, false, false, true), videos.map { it.upcoming })
        assertEquals(listOf(false, true, false, false), videos.map { it.live })
        assertEquals("1:02:00", videos[2].duration)
        assertNull(videos[0].duration)
    }

    // Both kinds of cards, as in December 2026.
    @Test fun marksVideosForMembers() {
        val renderer = """{"videoRenderer":{"videoId":"12345678901","title":{"simpleText":"Bonus"},
            "badges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_MEMBERS_ONLY","label":"Members only"}}]}}"""
        val lockup = """{"lockupViewModel":{"contentId":"12345678902","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
            "metadata":{"lockupMetadataViewModel":{"title":{"content":"Early"},"metadata":{"contentMetadataViewModel":{"metadataRows":[
            {"metadataParts":[{"text":{"content":"2 days ago"}}]},
            {"badges":[{"badgeViewModel":{"badgeStyle":"BADGE_MEMBERS_ONLY","badgeText":"Members first"}}]}]}}}}}}"""
        val open = """{"videoRenderer":{"videoId":"12345678903","title":{"simpleText":"Open"}}}"""
        val videos = parseSearch(menu(tab("videos", "$renderer,$lockup,$open")), uploads).items.filterIsInstance<SearchVideo>()
        assertEquals(listOf(true, true, false), videos.map { it.members })
        assertEquals("2 days ago", videos[1].detail)
    }

    @Test fun premiereBadgeIsNotADuration() {
        // While a premiere airs, the Videos tab puts "PREMIERE" where the duration goes.
        val items = listOf(
            """{"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Aired"},
            "thumbnailOverlays":[{"thumbnailOverlayTimeStatusRenderer":{"text":{"simpleText":"PREMIERE"},"style":"DEFAULT"}}]}}""",
            """{"lockupViewModel":{"contentId":"12345678901","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
            "metadata":{"lockupMetadataViewModel":{"title":{"content":"Aired"}}},
            "contentImage":{"thumbnailViewModel":{"overlays":[{"thumbnailBottomOverlayViewModel":{
            "badges":[{"thumbnailBadgeViewModel":{"text":"PREMIERE","badgeStyle":"THUMBNAIL_OVERLAY_BADGE_STYLE_PREMIERE"}}]}}]}}}}""",
        )
        val videos = parseSearch(menu(tab("videos", items.joinToString())), uploads).items.filterIsInstance<SearchVideo>()
        assertEquals(listOf(null, null), videos.map { it.duration })
        assertEquals(listOf(false, false), videos.map { it.upcoming })
    }

    @Test fun shortContinuationUsesOrdinaryVideoIdsOnlyOnShortsTab() {
        val response = """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
            {"richItemRenderer":{"content":{"shortsLockupViewModel":{
            "onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"12345678901"}}},
            "thumbnailViewModel":{"thumbnailViewModel":{"image":{"sources":[{"url":"https://i.ytimg.com/test"}]}}},
            "overlayMetadata":{"primaryText":{"content":"Hello"},"secondaryText":{"content":"12 views"}}}}}},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"next"}}}}
        ]}}]}"""
        val page = parseSearch(response, shorts)
        val clip = assertIs<SearchVideo>(page.items.single())
        assertEquals(VideoId("12345678901"), clip.id)
        assertEquals("Hello", clip.title)
        assertTrue(clip.short)
        assertEquals(owner, clip.channel)
        assertEquals("https://i.ytimg.com/test", clip.image)
        assertEquals("next", page.next)
        assertTrue(parseSearch(response, Feed.Query("hello")).items.isEmpty())
    }
}
