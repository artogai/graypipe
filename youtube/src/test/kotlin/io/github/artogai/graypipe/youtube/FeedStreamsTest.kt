package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import java.time.Instant
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/**
 * Atom lists announcements and finished streams like any upload. The Videos tab omits both; the Live tab
 * tells them apart. Fixtures follow responses from December 2026, with invented IDs and titles.
 */
class FeedStreamsTest {
    private val channel = Channel("UCabcdefghijklmnopqrstuv", "Example")
    private val now = Instant.parse("2026-12-26T22:00:00Z").toEpochMilli()
    private val upload = entry("upload00001", "2026-12-26T07:00:00Z", 58051)
    private val announcement = entry("upcoming001", "2026-12-26T16:18:00Z", 1)
    private val stream = entry("streamed001", "2026-12-21T17:07:00Z", 51930)
    private val videosTab = tab("videos", card("upload00001", "35:52", "58K views", "15 hours ago"))
    private val liveTab = tab("streams",
        card("upcoming001", "Upcoming", "4 waiting", "Scheduled for 12/27/26, 1:05 AM"),
        card("streamed001", "1:07:28", "51K views", "Streamed 5 days ago"))

    private fun entry(id: String, published: String, views: Int) =
        """<entry><yt:videoId>$id</yt:videoId><yt:channelId>${channel.id}</yt:channelId><title>$id</title>
        <link href="https://www.youtube.com/watch?v=$id"/><published>$published</published>
        <media:group><media:community><media:statistics views="$views"/></media:community></media:group></entry>"""

    private fun card(id: String, badge: String, vararg details: String) = """{"richItemRenderer":{"content":{
        "lockupViewModel":{"contentId":"$id","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
        "metadata":{"lockupMetadataViewModel":{"title":{"content":"$id on the tab"},"metadata":{"contentMetadataViewModel":{
        "metadataRows":[{"metadataParts":[${details.joinToString { """{"text":{"content":"$it"}}""" }}]}]}}}},
        "contentImage":{"thumbnailViewModel":{"overlays":[{"thumbnailBottomOverlayViewModel":{"badges":[
        {"thumbnailBadgeViewModel":{"text":"$badge","badgeStyle":"THUMBNAIL_OVERLAY_BADGE_STYLE_DEFAULT"}}]}}]}}}}}}"""

    private fun tab(path: String, vararg cards: String) = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
        {"tabRenderer":{"endpoint":{"commandMetadata":{"webCommandMetadata":{"url":"/@example/$path"}}},
        "content":{"richGridRenderer":{"contents":[${cards.joinToString()}]}}}}]}}}"""

    private class Pass(val update: ChannelUpdate, val requests: List<String>) {
        val durations get() = update.videos.associate { it.video.id.value to it.video.duration }
    }

    private val asked = mutableListOf<String>()

    /**
     * One check of a channel whose [confirmed] videos are in the feed. Without them it is the first check.
     * A null page makes its tab fail.
     */
    private fun check(vararg entries: String, confirmed: Set<String> = emptySet(),
        videos: String? = videosTab, live: String? = liveTab, region: SearchRegion = SearchRegion("en")): Pass = runBlocking {
        val atom = """<feed xmlns="http://www.w3.org/2005/Atom" xmlns:yt="http://www.youtube.com/xml/schemas/2015"
            xmlns:media="http://search.yahoo.com/mrss/"><yt:channelId>${channel.id}</yt:channelId>
            <author><name>Example</name></author>${entries.joinToString("")}</feed>"""
        val requests = mutableListOf<String>()
        asked.clear()
        val client = HttpClient(OkHttp) {
            engine {
                config {
                    addInterceptor { chain ->
                        val request = chain.request()
                        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
                        val (name, page) = when {
                            request.url.encodedPath == "/feeds/videos.xml" -> "atom" to atom
                            ChannelTab.VIDEOS.browseParams in body -> "videos" to videos
                            ChannelTab.LIVE.browseParams in body -> "live" to live
                            else -> error("Unexpected request ${request.url.encodedPath}")
                        }
                        requests += name
                        Regex("\"hl\":\"([^\"]+)").find(body)?.let { asked += it.groupValues[1] }
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(if (page == null) 500 else 200).message("").body(page.orEmpty().toResponseBody()).build()
                    }
                }
            }
            install(ContentNegotiation) { json() }
        }
        val source = YouTubeFeed(client, ApiPolicy(), { now }, {}, region = { region })
        try {
            val reconciled = if (confirmed.isEmpty()) 0 else now
            Pass(source.load(Subscription(channel, 1, reconciled = reconciled), emptyList(),
                confirmed.map(::VideoId).toSet()), requests)
        } finally {
            source.close()
            client.close()
        }
    }

    // Views cannot identify an announcement: visitors of its waiting page count too.
    @Test
    fun announcementWithViewsStaysOutOfTheFeed() {
        val pass = check(announcement, upload)
        assertEquals(setOf("upload00001"), pass.durations.keys)
        assertEquals(listOf(VideoId("upcoming001")), pass.update.withdrawn)
    }

    // The Live tab only adds the duration. Its age is rounded and its text says "Streamed".
    @Test
    fun finishedStreamTakesItsDurationFromTheLiveTab() {
        val row = check(upload, stream).update.videos.single { it.video.id.value == "streamed001" }
        assertEquals("1:07:28", row.video.duration)
        assertEquals("51930 views", row.video.detail)
        assertEquals("${row.video.id.value} on the tab", row.video.title)
        assertTrue(row.fromTab)
        assertEquals(Instant.parse("2026-12-21T17:07:00Z").toEpochMilli(), row.published)
        assertTrue(row.exact)
    }

    @Test
    fun oneLiveRequestCoversEveryEntryMissingFromVideos() {
        assertEquals(listOf("atom", "videos", "live"), check(announcement, upload, stream).requests)
    }

    @Test
    fun channelWithoutStreamsNeverAsksForTheLiveTab() {
        assertEquals(listOf("atom", "videos"), check(upload).requests)
    }

    // Unknown entries wait for the next check instead of showing a possible announcement.
    @Test
    fun failedLiveTabHoldsBackOnlyTheUnknownEntries() {
        val pass = check(announcement, upload, live = null)
        assertEquals(mapOf<String, String?>("upload00001" to "35:52"), pass.durations)
        assertEquals(emptyList(), pass.update.withdrawn)
        assertFalse(pass.update.reconciled)
        assertTrue(pass.update.partial)
    }

    @Test
    fun failedVideosTabKeepsOnlyConfirmedEntries() {
        val pass = check(announcement, upload, stream, confirmed = setOf("upload00001"), videos = null)
        assertEquals(setOf("upload00001"), pass.durations.keys)
        assertEquals(emptyList(), pass.update.withdrawn)
        assertTrue(pass.update.partial)
    }

    @Test
    fun confirmedEntriesNeedOnlyAtom() {
        val pass = check(upload, stream, confirmed = setOf("upload00001", "streamed001"))
        assertEquals(listOf("atom"), pass.requests)
        assertEquals(setOf("upload00001", "streamed001"), pass.durations.keys)
    }

    // Atom keeps listing a waiting announcement, also when newer uploads are already in the feed.
    @Test
    fun waitingAnnouncementStaysOutUntilTheStreamHasAired() {
        val waiting = check(announcement, upload, confirmed = setOf("upload00001"))
        assertEquals(setOf("upload00001"), waiting.durations.keys)
        assertFalse(waiting.update.partial)
        assertEquals(listOf(1, 0, 1), waiting.update.run { listOf(new, added, upcoming) })
        val aired = check(announcement, upload, confirmed = setOf("upload00001"),
            live = tab("streams", card("upcoming001", "58:10", "12K views", "Streamed 2 hours ago")))
        assertEquals("58:10", aired.durations["upcoming001"])
        assertEquals(emptyList(), aired.update.withdrawn)
    }

    private fun forMembers(card: String) = card.replace("\"metadataRows\":[",
        "\"metadataRows\":[{\"badges\":[{\"badgeViewModel\":{\"badgeStyle\":\"BADGE_MEMBERS_ONLY\",\"badgeText\":\"Members first\"}}]},")

    // Atom lists a video for members only once it opens to everyone.
    @Test
    fun videoForMembersEntersTheFeedWhenItOpens() {
        val early = card("members0001", "10:00", "2 days ago")
        val normal = card("upload00001", "35:52", "58K views", "15 hours ago")
        val closed = check(upload, videos = tab("videos", forMembers(early), normal))
        assertEquals(setOf("upload00001"), closed.durations.keys)
        // A copy that an earlier version saved leaves the feed.
        assertEquals(listOf(VideoId("members0001")), closed.update.withdrawn)
        val open = check(entry("members0001", "2026-12-26T20:00:00Z", 900), upload, confirmed = setOf("upload00001"),
            videos = tab("videos", early, normal))
        assertEquals("10:00", open.durations["members0001"])
        assertEquals(emptyList(), open.update.withdrawn)
        // Without an entry in Atom, the weekly reconciliation finds it.
        assertEquals("10:00", check(upload, videos = tab("videos", early, normal)).durations["members0001"])
    }

    @Test
    fun asksForTabsInTheLanguageOfTheChannelPage() {
        val videos = tab("videos", card("upload00001", "35:52", "58 тыс. просмотров", "15 часов назад"),
            card("older000001", "10:00", "13 тыс. просмотров", "3 дня назад"))
        val live = tab("streams", card("streamed001", "1:07:28", "51 тыс. просмотров", "Трансляция закончилась 5 дней назад"))
        val pass = check(upload, stream, videos = videos, live = live, region = SearchRegion("ru"))
        assertEquals(listOf("ru", "ru"), asked)
        assertEquals(setOf("upload00001", "streamed001", "older000001"), pass.durations.keys)
        // Ages in other languages are not understood.
        check(upload, region = SearchRegion("de"))
        assertEquals(listOf("en"), asked)
    }

    @Test
    fun entryOnNeitherTabStaysOut() {
        val pass = check(entry("elsewhere01", "2026-12-26T10:00:00Z", 900), upload)
        assertEquals(listOf(2, 1, 0), pass.update.run { listOf(new, added, upcoming) })
        assertEquals(setOf("upload00001"), pass.durations.keys)
    }

    // Storage drops old videos, so they are never confirmed. A quiet channel must not browse for them each time.
    @Test
    fun expiredEntriesAskForNoTab() {
        val pass = check(entry("expired0001", "2026-06-01T10:00:00Z", 900), upload, confirmed = setOf("upload00001"))
        assertEquals(listOf("atom"), pass.requests)
        assertEquals(setOf("upload00001"), pass.durations.keys)
    }
}
