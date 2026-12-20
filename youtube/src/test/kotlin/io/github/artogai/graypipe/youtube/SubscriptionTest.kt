package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.time.Instant
import kotlin.test.*

class SubscriptionTest {
    private val channel = Channel("UCabcdefghijklmnopqrstuv", "Planes, trains and \"cars\"")

    @Test
    fun importsOnlyYoutubeAndRoundTripsEscapedNames() {
        val csv = "Channel ID,Channel URL,Channel title\n" +
            "${channel.id},https://www.youtube.com/channel/${channel.id},\"Planes, trains and \"\"cars\"\"\"\n" +
            "${channel.id},,duplicate\nbad,,not a channel"
        val rows = SubscriptionFiles.decode(csv)
        assertEquals(listOf(channel), rows)
        val json = SubscriptionFiles.encode(rows)
        assertEquals(rows, SubscriptionFiles.decode(json))
        assertFails { SubscriptionFiles.decode(json.replace("\"service_id\":0", "\"service_id\":1")) }
    }

    private fun feed() = """<feed xmlns="http://www.w3.org/2005/Atom"
        xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/">
        <yt:channelId>${channel.id}</yt:channelId><author><name>Новое имя</name></author>
        <entry><yt:videoId>abcdefghijk</yt:videoId><yt:channelId>${channel.id}</yt:channelId>
        <title>News &amp; views</title><published>2026-11-05T04:23:00+00:00</published>
        <media:group><media:community><media:statistics views="169"/></media:community></media:group></entry>
        <entry><yt:videoId>12345678901</yt:videoId><yt:channelId>${channel.id}</yt:channelId>
        <title>Short</title><link href="https://www.youtube.com/shorts/12345678901"/>
        <published>2026-11-06T04:23:00+00:00</published></entry></feed>"""

    @Test
    fun validatesIdentityAndReadsExactTimestamp() {
        val update = parseFeed(feed(), channel)
        val row = update.videos.single()
        assertEquals("Новое имя", update.channel.title)
        assertEquals("News & views", row.video.title)
        assertEquals("169 views", row.video.detail)
        assertEquals(Instant.parse("2026-11-05T04:23:00Z").toEpochMilli(), row.published)
        assertFails { parseFeed(feed(), channel.copy(id = "another")) }
        assertFails { parseFeed("<!DOCTYPE feed>" + feed(), channel) }
        val relative = datedUploads(listOf(row.video.copy(detail = "45K views · 2 days ago")), row.published)
        assertEquals(row.published - 2 * DAY, relative.single().published)
        assertFalse(relative.single().exact)
    }

    // Since December 2026 the feed header omits the "UC" prefix while entries keep the full ID.
    @Test
    fun acceptsFeedHeaderWithoutTheChannelPrefix() {
        val xml = feed().replaceFirst("<yt:channelId>${channel.id}", "<yt:channelId>${channel.id.removePrefix("UC")}")
        assertEquals("abcdefghijk", parseFeed(xml, channel).videos.single().video.id.value)
        assertFails { parseFeed(xml.replace("<yt:channelId>${channel.id.removePrefix("UC")}", "<yt:channelId>other"), channel) }
        // If entries lose the prefix too, they must not be dropped silently.
        val bare = feed().replace("<yt:channelId>${channel.id}", "<yt:channelId>${channel.id.removePrefix("UC")}")
        assertEquals("abcdefghijk", parseFeed(bare, channel).videos.single().video.id.value)
    }

    // Android 8-13 java.time rejects offsets in Instant.parse, and one bad entry must not drop the feed.
    @Test
    fun readsOffsetTimestampsAndSkipsOnlyMalformedEntries() {
        val xml = feed()
            .replace("2026-11-05T04:23:00+00:00", "2026-11-05T06:23:00+02:00")
            .replace("</feed>", """<entry><yt:videoId>zyxwvutsrqp</yt:videoId><yt:channelId>${channel.id}</yt:channelId>
                <title>Broken</title><published>yesterday</published></entry></feed>""")
        val update = parseFeed(xml, channel)
        assertEquals(listOf("abcdefghijk"), update.videos.map { it.video.id.value })
        assertEquals(Instant.parse("2026-11-05T04:23:00Z").toEpochMilli(), update.videos.single().published)
    }

    @Test
    fun reconcilesOnlyWhenNeededAndKeepsExactTimes() = runBlocking {
        val routes = mutableListOf<String>()
        val page = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{
          "richGridRenderer":{"contents":[{"richItemRenderer":{"content":{"videoRenderer":{
            "videoId":"abcdefghijk","title":{"simpleText":"A video"},"lengthText":{"simpleText":"2:03"},
            "publishedTimeText":{"simpleText":"2 days ago"}
          }}}}]}
        }}}]}}}"""
        val client = HttpClient(OkHttp) {
            engine {
                config {
                    addInterceptor { chain ->
                        val route = chain.request().url.encodedPath
                        routes.add(route)
                        val payload = if (route == "/feeds/videos.xml") feed() else page
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK").body(payload.toResponseBody()).build()
                    }
                }
            }
            install(ContentNegotiation) { json() }
        }
        val source = YouTubeFeed(client, ApiPolicy())
        try {
            val sub = Subscription(channel, 1)
            val initial = source.load(sub, emptyList())
            assertTrue(initial.reconciled)
            val entry = initial.videos.single()
            assertEquals("2:03", entry.video.duration)
            assertEquals(Instant.parse("2026-11-05T04:23:00Z").toEpochMilli(), entry.published)
            source.load(sub.copy(latest = entry.published, reconciled = System.currentTimeMillis()), emptyList())
            assertEquals(listOf("/feeds/videos.xml", "/youtubei/v1/browse", "/feeds/videos.xml"), routes)
        } finally {
            source.close()
            client.close()
        }
    }

    // A rejected feed used to look like a network error, which hid a format change on every channel.
    @Test
    fun reportsWhetherTheAtomFeedWasMissingOrRejected() = runBlocking {
        var atom: Pair<Int, String> = 200 to feed().replace(channel.id, "UCzzzzzzzzzzzzzzzzzzzzzz")
        val page = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{
          "richGridRenderer":{"contents":[]}}}}]}}}"""
        val client = HttpClient(OkHttp) {
            engine {
                config {
                    addInterceptor { chain ->
                        val (code, body) = if (chain.request().url.encodedPath == "/feeds/videos.xml") atom else 200 to page
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(code).message("x").body(body.toResponseBody()).build()
                    }
                }
            }
            install(ContentNegotiation) { json() }
        }
        val source = YouTubeFeed(client, ApiPolicy(), pause = {})
        try {
            assertEquals(AtomStatus.REJECTED, source.load(Subscription(channel, 1), emptyList()).atom)
            atom = 404 to ""
            assertEquals(AtomStatus.MISSING, source.load(Subscription(channel, 1), emptyList()).atom)
            atom = 200 to feed()
            assertEquals(AtomStatus.OK, source.load(Subscription(channel, 1), emptyList()).atom)
        } finally {
            source.close()
            client.close()
        }
    }

    @Test
    fun preservesRssWhenRateLimitedDuringEitherRequest() = runBlocking {
        for (limitOn in 1..2) {
            val policy = ApiPolicy()
            var requests = 0
            val client = HttpClient(OkHttp) {
                engine {
                    config {
                        addInterceptor { chain ->
                            if (++requests == limitOn) policy.pause("30")
                            val rss = requests == 1
                            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                                .code(if (rss) 200 else 429).message("test")
                                .body((if (rss) feed() else "").toResponseBody()).build()
                        }
                    }
                }
                install(ContentNegotiation) { json() }
            }
            val source = YouTubeFeed(client, policy)
            try {
                val sub = Subscription(channel, 1)
                val update = source.load(sub, emptyList())
                assertFalse(update.reconciled)
                assertEquals("News & views", update.videos.single().video.title)
                assertEquals(SearchProblem.RATE_LIMIT,
                    assertFailsWith<SearchFailure> { source.load(sub, emptyList()) }.problem)
                assertEquals(limitOn, requests)
            } finally {
                source.close()
                client.close()
            }
        }
    }

    private fun browseClient(routes: MutableList<String>) = HttpClient(OkHttp) {
        val page = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{
          "richGridRenderer":{"contents":[]}}}}]}}}"""
        engine {
            config {
                addInterceptor { chain ->
                    val route = chain.request().url.encodedPath
                    routes += route
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body((if (route == "/feeds/videos.xml") feed() else page).toResponseBody()).build()
                }
            }
        }
        install(ContentNegotiation) { json() }
    }

    // After an import every channel reconciled at once, and did so again every seven days.
    // Spread each channel's check over two days and space the browse calls of one pass.
    @Test
    fun spreadsReconciliationAndSpacesBrowseCalls() = runBlocking {
        val periods = (0 until 300).map { reconcileEvery("UC" + it.toString().padStart(22, 'a')) }
        assertTrue(periods.all { it in 6 * DAY until 8 * DAY })
        assertTrue(periods.max() - periods.min() > DAY)
        var clock = 10 * DAY
        val waits = mutableListOf<Long>()
        val routes = mutableListOf<String>()
        val client = browseClient(routes)
        val source = YouTubeFeed(client, ApiPolicy(), { clock }, { waits += it; clock += it })
        try {
            val latest = Instant.parse("2026-11-05T04:23:00Z").toEpochMilli()
            val due = reconcileEvery(channel.id)
            source.load(Subscription(channel, 1, latest = latest, reconciled = clock - due + 1), emptyList())
            assertEquals(listOf("/feeds/videos.xml"), routes)
            source.load(Subscription(channel, 1, latest = latest, reconciled = clock - due), emptyList())
            source.load(Subscription(channel, 1), emptyList())
            assertEquals(2, routes.count { it == "/youtubei/v1/browse" })
            assertEquals(1, waits.size)
            assertTrue(waits.all { it in 1500L..3000L }, "$waits")
        } finally {
            source.close()
            client.close()
        }
    }

    // Atom lists scheduled streams and premieres with no views. The Videos tab omits them.
    @Test
    fun skipsScheduledStreamsThatTheVideosTabOmits() = runBlocking {
        val upcoming = """<entry><yt:videoId>upcoming001</yt:videoId><yt:channelId>${channel.id}</yt:channelId>
        <title>Live in two days</title><published>2026-11-07T04:23:00+00:00</published>
        <media:group><media:community><media:statistics views="0"/></media:community></media:group></entry></feed>"""
        val xml = feed().replace("</feed>", upcoming)
        val routes = mutableListOf<String>()
        val client = HttpClient(OkHttp) {
            engine {
                config {
                    addInterceptor { chain ->
                        val route = chain.request().url.encodedPath
                        routes += route
                        val page = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{
                          "richGridRenderer":{"contents":[]}}}}]}}}"""
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body((if (route == "/feeds/videos.xml") xml else page).toResponseBody()).build()
                    }
                }
            }
            install(ContentNegotiation) { json() }
        }
        val source = YouTubeFeed(client, ApiPolicy(), pause = {})
        try {
            // A new entry loads the Videos tab, which does not list the stream.
            val update = source.load(Subscription(channel, 1), emptyList())
            assertEquals(listOf("abcdefghijk"), update.videos.map { it.video.id.value })
            assertEquals(listOf(VideoId("upcoming001")), update.withdrawn)
            // The unwatched entry never advances latest, so later passes still see it as newer. Once the
            // Videos tab was asked after it appeared, it is left out without another browse call. It is not
            // withdrawn: an earlier Videos tab may have confirmed it as a new upload with no views yet.
            routes.clear()
            val latest = Instant.parse("2026-11-05T04:23:00Z").toEpochMilli()
            val quiet = source.load(Subscription(channel, 1, latest = latest, reconciled = System.currentTimeMillis()), emptyList())
            assertEquals(listOf("abcdefghijk"), quiet.videos.map { it.video.id.value })
            assertEquals(emptyList(), quiet.withdrawn)
            assertEquals(listOf("/feeds/videos.xml"), routes)
        } finally {
            source.close()
            client.close()
        }
    }
}
