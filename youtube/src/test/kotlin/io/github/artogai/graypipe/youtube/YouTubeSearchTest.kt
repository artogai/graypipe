package io.github.artogai.graypipe.youtube

import io.ktor.client.HttpClient
import io.github.artogai.graypipe.core.*
import io.ktor.client.engine.okhttp.OkHttp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class YouTubeSearchTest {
    @Test
    fun suggestionsRequestAndDecodeUtf8() = runBlocking {
        var url: HttpUrl? = null
        val http = HttpClient(OkHttp) {
            engine {
                config {
                    addInterceptor { chain ->
                        // Return a fixture before DNS or a socket connection.
                        url = chain.request().url
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", "application/json; charset=UTF-8")
                            .body("""["как приготовить",[["как приготовить рис",0,[512]]]]""".toResponseBody())
                            .build()
                    }
                }
            }
        }
        var region = SearchRegion()
        val search = YouTubeSearch(http, ApiPolicy()) { region }
        try {
            // Unset fields follow the device, so clearing a choice restores the original behavior.
            search.suggestions("как приготовить")
            val device = java.util.Locale.getDefault()
            assertEquals(device.language.ifBlank { "en" }, url?.queryParameter("hl"))
            assertEquals(device.country.ifBlank { "US" }, url?.queryParameter("gl"))
            region = SearchRegion(language = "de", country = "AT")
            val hints = search.suggestions("как приготовить")
            assertEquals("de", url?.queryParameter("hl"))
            assertEquals("AT", url?.queryParameter("gl"))
            assertEquals("UTF-8", url?.queryParameter("ie"))
            assertEquals("UTF-8", url?.queryParameter("oe"))
            assertEquals("как приготовить", url?.queryParameter("q"))
            assertEquals(listOf("как приготовить рис"), hints)
        } finally {
            search.close()
            http.close()
        }
    }

    @Test
    fun loadsStreamsOnceWhenVideosReturnsOnlyTheChannelMenu() = runBlocking {
        val menu = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
            {"tabRenderer":{"endpoint":{"browseEndpoint":{"params":"${ChannelTab.LIVE.browseParams}"}}}}
        ]}}}"""
        val live = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
            {"tabRenderer":{"content":{"richGridRenderer":{"contents":[
                {"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Replay"}}}
            ]}}}}
        ]}}}"""
        val requests = mutableListOf<String>()
        val http = HttpClient(OkHttp) {
            engine {
                config {
                    addInterceptor { chain ->
                        val body = okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                        requests.add(body)
                        val fixture = if (body.contains(ChannelTab.LIVE.browseParams)) live else menu
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK").header("Content-Type", "application/json")
                            .body(fixture.toResponseBody()).build()
                    }
                }
            }
        }
        val api = YouTubeSearch(http, ApiPolicy())
        try {
            val first = api.page(Feed.Uploads(Channel("UCabcdefghijklmnopqrstuv", "Radio")))
            assertEquals(listOf(ChannelTab.LIVE), first.channelTabs)
            assertEquals("Replay", first.items.single().title)
            assertEquals(2, requests.size)
        } finally {
            api.close()
            http.close()
        }
    }
}
