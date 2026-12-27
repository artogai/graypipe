package io.github.artogai.graypipe.core

import kotlin.test.*

class YouTubeLinkTest {
    private val id = "arj7oStGLkU"

    @Test
    fun publicLinkIncludesWholeSecondsOnlyWhenRequested() {
        val video = VideoId(id)
        assertEquals("https://youtu.be/$id", YouTubeLink.publicUrl(video))
        assertEquals("https://youtu.be/$id?t=3672", YouTubeLink.publicUrl(video, 3_672_999))
        assertEquals("https://youtu.be/$id?t=0", YouTubeLink.publicUrl(video, -1))
    }

    @Test
    fun parsesVideoLinksWithoutForwardingTrackingParameters() {
        for (url in listOf(
            " https://youtu.be/$id?si=test ",
            "https://www.youtube.com/watch?list=PL123&v=$id&t=10",
            "https://youtube.com/embed/$id/",
            "https://music.youtube.com/watch?v=$id",
            "https://youtube.com/live/$id",
        )) assertEquals(LinkTarget(VideoId(id)), YouTubeLink.parse(url), url)
    }

    @Test
    fun knowsAShortByItsLink() =
        assertEquals(LinkTarget(VideoId(id), short = true), YouTubeLink.parse("m.youtube.com/shorts/$id#fragment"))

    @Test
    fun keepsThePlaylistOfALink() {
        val list = "PLabcdefghij-_1234"
        assertEquals(LinkTarget(null, list), YouTubeLink.parse("https://www.youtube.com/playlist?list=$list&si=x"))
        assertEquals(LinkTarget(null, list), YouTubeLink.find("My course: https://youtube.com/playlist?list=$list."))
        assertEquals(LinkTarget(VideoId(id), list), YouTubeLink.parse("https://www.youtube.com/watch?v=$id&list=$list&index=3"))
        assertEquals(LinkTarget(VideoId(id), list), YouTubeLink.parse("https://youtu.be/$id?list=$list"))
        assertEquals(LinkTarget(null, list), YouTubeLink.parse("https://www.youtube.com/embed/videoseries?list=$list"))
        assertNull(YouTubeLink.parse("https://www.youtube.com/embed/videoseries"))
        // Mixes and private lists cannot open without sign-in. Their video still plays.
        for (other in listOf("RD$id", "WL", "LL")) {
            assertEquals(LinkTarget(VideoId(id)), YouTubeLink.parse("https://www.youtube.com/watch?v=$id&list=$other"))
            assertNull(YouTubeLink.parse("https://www.youtube.com/playlist?list=$other"))
        }
    }

    @Test
    fun knowsChannels() {
        val channel = "UCabcdefghijklmnopqrstuv"
        for ((url, name) in listOf(
            "https://www.youtube.com/channel/$channel" to channel, "youtube.com/channel/$channel/videos?view=0" to channel,
            "https://www.youtube.com/@space.lab?si=x" to "@space.lab", "https://m.youtube.com/@space/live" to "@space",
            "https://www.youtube.com/@%D0%BA%D0%BE%D1%82" to "@%D0%BA%D0%BE%D1%82",
            "http://youtube.com/c/Space/" to "c/Space", "https://www.youtube.com/user/space/about" to "user/space",
        )) assertEquals(LinkTarget(null, channel = name), YouTubeLink.parse(url), url)
        assertEquals(LinkTarget(null, channel = "@space"), YouTubeLink.find("More: https://www.youtube.com/@space."))
        for (url in listOf("https://www.youtube.com/channel/UCshort", "https://www.youtube.com/channel/${channel}x",
            "https://www.youtube.com/c/", "https://www.youtube.com/@", "https://youtu.be/@space", "https://www.youtube.com/feed/trending"))
            assertNull(YouTubeLink.parse(url), url)
        assertEquals("https://www.youtube.com/channel/$channel", YouTubeLink.channelUrl(channel))
        assertEquals("https://www.youtube.com/@space", YouTubeLink.channelUrl("@space"))
    }

    @Test
    fun rejectsUnrelatedHostsAndAmbiguousOrMalformedLinks() {
        for (url in listOf(
            "https://youtube.com.example/watch?v=$id", "https://youtube.com@evil.org/watch?v=$id",
            "https://youtube.com/watch?v=$id&v=$id", "https://youtu.be/$id/extra",
            "https://youtu.be/short", "https://youtube.com/playlist", "file:///watch?v=$id",
        )) assertNull(YouTubeLink.parse(url), url)
    }

    @Test
    fun findsSharedLinkInsideSurroundingText() {
        for (text in listOf(
            "Watch this https://youtu.be/$id",
            "Great talk\n\nhttps://www.youtube.com/watch?v=$id&si=x",
            "(https://youtu.be/$id).",
            "«https://m.youtube.com/live/$id»",
        )) assertEquals(LinkTarget(VideoId(id)), YouTubeLink.find(text), text)
        assertEquals(LinkTarget(VideoId(id)), YouTubeLink.find(" https://youtu.be/$id "))
        assertNull(YouTubeLink.find("See https://example.com/watch?v=$id and youtu.be/short"))
    }
}
