package io.github.artogai.graypipe.youtube

import io.ktor.client.request.get
import io.ktor.client.request.header
import java.io.IOException
import kotlin.test.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ApiPolicyTest {
    private var clock = 0L
    private val policy = ApiPolicy({ clock }, { clock += it })

    @Test
    fun spacesRequestsAndCapsEachExtraction() {
        policy.begin()
        repeat(12) { policy.reserve() }
        assertEquals(2750L, clock)
        assertFailsWith<IOException> { policy.reserve() }
        policy.begin()
        policy.reserve()
        assertEquals(3000L, clock)
    }

    @Test
    fun rateLimitStopsCurrentExtractionAndSurvivesNewAttempts() {
        policy.begin()
        policy.pause("2")
        assertTrue(policy.received429)
        assertFailsWith<IOException> { policy.reserve() }
        clock = 2000L
        assertFailsWith<IOException> { policy.reserve() }
        policy.begin()
        policy.reserve()
        policy.pause("Thu, 01 Jan 1970 00:00:05 GMT")
        policy.begin()
        clock = 4999L
        assertFailsWith<IOException> { policy.reserve() }
        clock++
        policy.reserve()
    }

    // YouTube rarely sends Retry-After, and its limits last far longer than a minute.
    @Test
    fun missingRetryAfterBacksOffLongerUntilARequestSucceeds() {
        for ((minutes, value) in listOf(1L to null, 5L to "invalid", 15L to null, 60L to null, 60L to null)) {
            policy.pause(value)
            clock += minutes * 60_000 - 1
            assertTrue(policy.limited(), "$minutes")
            clock++
            assertFalse(policy.limited(), "$minutes")
        }
        // Only an hour without limits after the last pause resets the sequence. A successful
        // response cannot: Atom feeds and visitor requests succeed while browse stays limited.
        clock += 60 * 60_000
        policy.pause(null)
        clock += 60 * 60_000 - 1
        assertTrue(policy.limited())
        clock += 60 * 60_000 + 2
        policy.pause(null)
        clock += 60_000
        assertFalse(policy.limited())
    }

    @Test
    fun interceptorStopsLibraryRetriesAfter429() {
        var calls = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(policy)
            .addInterceptor { chain ->
                calls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .header("Retry-After", "15")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
        val request = Request.Builder().url("https://example.invalid/").build()
        policy.begin()
        repeat(2) {
            assertFailsWith<IOException> { client.newCall(request).execute().close() }
        }
        assertEquals(1, calls)
        assertTrue(policy.received429)
        clock += 15000
        assertFalse(policy.limited())
    }

    @Test
    fun onlyExplicitRetryAfterBlocksOtherComponents() {
        val shared = java.util.concurrent.atomic.AtomicLong()
        val feed = ApiPolicy({ clock }, sharedDeadline = shared)
        val playback = ApiPolicy({ clock }, sharedDeadline = shared)
        playback.begin()
        feed.pause(null)
        playback.reserve()
        assertFalse(playback.limited())
        assertTrue(feed.limited())
        feed.pause("15")
        assertFailsWith<IOException> { playback.reserve() }
        clock = 15000
        playback.reserve()
        assertTrue(feed.limited())
        clock = 60000
        assertFalse(feed.limited())
    }

    // Plain requests such as Atom feeds, captions and images used to announce "Ktor client" or
    // "okhttp/…". Client requests keep the identity InnerTubeX chose for them.
    @Test
    fun plainRequestsUseTheBrowserIdentity() = kotlinx.coroutines.runBlocking {
        val agents = mutableListOf<String?>()
        val client = youtubeClient(okhttp3.ConnectionPool(), null) { chain ->
            agents += chain.request().header("User-Agent")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("".toResponseBody()).build()
        }
        try {
            client.get("https://www.youtube.com/feeds/videos.xml")
            client.get("https://www.youtube.com/youtubei/v1/player") { header("User-Agent", "com.google.ios.youtube/1") }
        } finally {
            client.close()
        }
        assertEquals<List<String?>>(listOf(BrowserIdentity.userAgent, "com.google.ios.youtube/1"), agents)
        val images = OkHttpClient.Builder().addInterceptor(BrowserIdentity.interceptor).addInterceptor { chain ->
            agents += chain.request().header("User-Agent")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("".toResponseBody()).build()
        }.build()
        images.newCall(Request.Builder().url("https://i.ytimg.com/vi/x/hq.jpg").build()).execute().close()
        assertEquals(BrowserIdentity.userAgent, agents.last())
    }
}
