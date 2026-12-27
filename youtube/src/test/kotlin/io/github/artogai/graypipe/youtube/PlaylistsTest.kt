package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*

/** The shapes follow responses from December 2026, with invented IDs and titles. */
class PlaylistsTest {
    private val owner = Channel("UCabcdefghijklmnopqrstuv", "Space")
    private val tab = Feed.Uploads(owner, ChannelTab.PLAYLISTS)

    private fun card(id: String, title: String, type: String = "PLAYLIST") = """{"lockupViewModel":{"contentId":"$id",
        "contentType":"LOCKUP_CONTENT_TYPE_$type","metadata":{"lockupMetadataViewModel":{"title":{"content":"$title"}}},
        "contentImage":{"collectionThumbnailViewModel":{"primaryThumbnail":{"thumbnailViewModel":{
        "image":{"sources":[{"url":"https://i.ytimg.com/vi/12345678901/hq.jpg","width":480}]},
        "overlays":[{"thumbnailOverlayBadgeViewModel":{"thumbnailBadges":[{"thumbnailBadgeViewModel":{"text":"13 videos"}}]}}]}}}}}}"""

    private fun video(id: String, author: String? = null) = """{"lockupViewModel":{"contentId":"$id",
        "contentType":"LOCKUP_CONTENT_TYPE_VIDEO","metadata":{"lockupMetadataViewModel":{"title":{"content":"Flight $id"},
        "metadata":{"contentMetadataViewModel":{"metadataRows":[${author?.let { """{"metadataParts":[{"text":{"content":"$it",
        "commandRuns":[{"onTap":{"innertubeCommand":{"browseEndpoint":{"browseId":"${owner.id}"}}}}]}}]},""" }.orEmpty()}
        {"metadataParts":[{"text":{"content":"9.1M views"}},{"text":{"content":"2 years ago"}}]}]}}}},
        "contentImage":{"thumbnailViewModel":{}}}}"""

    private fun cursor(token: String) = """{"continuationItemViewModel":{"continuationCommand":{"innertubeCommand":{
        "continuationCommand":{"token":"$token"}}}}}"""

    private fun channel(selected: String, sections: String) = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
        {"tabRenderer":{"endpoint":{"commandMetadata":{"webCommandMetadata":{"url":"/@space/videos"}}}}},
        {"tabRenderer":{"endpoint":{"commandMetadata":{"webCommandMetadata":{"url":"/@space/$selected"}}},
        "content":{"sectionListRenderer":{"contents":[$sections]}}}}]}}}"""

    private fun page(rows: String, beside: String = "") = """{"metadata":{"playlistMetadataRenderer":{"title":"Course"}},"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{
        "content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[$rows]}}$beside]}}}}]}}}"""

    @Test fun readsPlaylistsAndCoursesOfAChannel() {
        val more = """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"next"}}}}"""
        val result = parseSearch(channel("playlists", """{"itemSectionRenderer":{"contents":[{"gridRenderer":{"items":[
            ${card("PLaaaaaaaaaa1", "Puzzles")},${card("PLaaaaaaaaaa2", "Basics", "COURSE")},${video("12345678901")},$more]}}]}}"""), tab)
        assertEquals(listOf(ChannelTab.VIDEOS, ChannelTab.PLAYLISTS), result.channelTabs)
        assertEquals(listOf("Puzzles", "Basics"), result.items.map { it.title })
        assertEquals(Playlist("PLaaaaaaaaaa1", "Puzzles", "https://i.ytimg.com/vi/12345678901/hq.jpg", owner, "13 videos"),
            result.items.first())
        assertEquals("next", result.next)
    }

    @Test fun readsPlaylistsGroupedInShelves() {
        fun shelf(id: String) = """{"itemSectionRenderer":{"contents":[{"shelfRenderer":{"content":{
            "horizontalListRenderer":{"items":[${card(id, id)}]}}}}]}}"""
        val result = parseSearch(channel("playlists", shelf("PLaaaaaaaaaa1") + "," + shelf("PLaaaaaaaaaa2")), tab)
        assertEquals(listOf("PLaaaaaaaaaa1", "PLaaaaaaaaaa2"), result.items.map { it.title })
    }

    // YouTube answers with Home when a channel has no playlists.
    @Test fun doesNotTakeHomeForPlaylists() {
        val home = channel("featured", """{"itemSectionRenderer":{"contents":[{"shelfRenderer":{"content":{
            "horizontalListRenderer":{"items":[${card("PLaaaaaaaaaa1", "Picked")}]}}}}]}}""")
        val result = parseSearch(home, tab)
        assertEquals(listOf(ChannelTab.VIDEOS), result.channelTabs)
        assertTrue(result.items.isEmpty())
    }

    @Test fun readsVideosInOrderAndTheCursorInTheList() {
        val first = parsePlaylist(page("${video("12345678902", "Space")},${video("12345678901")},${cursor("more")}"))
        val videos = first.items.map { it as SearchVideo }
        assertEquals(listOf("12345678902", "12345678901"), videos.map { it.id.value })
        assertEquals(listOf(owner.id, null), videos.map { it.channel?.id })
        assertEquals(listOf("9.1M views · 2 years ago"), videos.map { it.detail }.distinct())
        assertEquals("more", first.next)
        assertEquals("Course", first.title, "A link brings no title")
        val second = parsePlaylist("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{
            "continuationItems":[${video("12345678903")},${cursor("last")}]}}]}""")
        assertEquals("Flight 12345678903", second.items.single().title)
        assertEquals("last", second.next)
    }

    // The cursor beside the section of a short playlist answers without any rows.
    @Test fun shortPlaylistEndsWithoutAnotherRequest() {
        val short = """{"richGridRenderer":{"contents":[{"richItemRenderer":{"content":{"shortsLockupViewModel":{
            "onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"12345678901"}}},
            "overlayMetadata":{"primaryText":{"content":"Clip"},"secondRow":{"metadataParts":[{"text":{"content":"5K views"}}]}}}}}}]}}"""
        val result = parsePlaylist(page(short, "," + cursor("empty")))
        assertEquals("Clip", result.items.single().title)
        assertEquals("5K views", (result.items.single() as SearchVideo).detail)
        assertNull(result.next)
    }

    @Test fun missingPlaylistIsAProblem() {
        assertFailsWith<SearchFailure> { parsePlaylist("""{"alerts":[{"alertRenderer":{"type":"ERROR"}}]}""") }
    }
}
