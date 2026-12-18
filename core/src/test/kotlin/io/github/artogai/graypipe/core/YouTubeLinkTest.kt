package io.github.artogai.graypipe.core

import kotlin.test.*

class YouTubeLinkTest {
    private val id = "arj7oStGLkU"

    @Test
    fun parsesVideoLinksWithoutForwardingTrackingParameters() {
        for (url in listOf(
            " https://youtu.be/$id?si=test ",
            "https://www.youtube.com/watch?list=PL123&v=$id&t=10",
            "m.youtube.com/shorts/$id#fragment",
            "https://youtube.com/embed/$id/",
            "https://music.youtube.com/watch?v=$id",
            "https://youtube.com/live/$id",
        )) assertEquals(VideoId(id), YouTubeLink.parse(url), url)
    }

    @Test
    fun rejectsUnrelatedHostsAndAmbiguousOrMalformedLinks() {
        for (url in listOf(
            "https://youtube.com.example/watch?v=$id", "https://youtube.com@evil.org/watch?v=$id",
            "https://youtube.com/watch?v=$id&v=$id", "https://youtu.be/$id/extra",
            "https://youtu.be/short", "https://youtube.com/playlist?list=$id", "file:///watch?v=$id",
        )) assertNull(YouTubeLink.parse(url), url)
    }
}
