package io.github.artogai.graypipe.youtube

import io.ktor.client.HttpClient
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
        val search = YouTubeSearch(http, ApiPolicy())
        try {
            val hints = search.suggestions("как приготовить")
            assertEquals("UTF-8", url?.queryParameter("ie"))
            assertEquals("UTF-8", url?.queryParameter("oe"))
            assertEquals("как приготовить", url?.queryParameter("q"))
            assertEquals(listOf("как приготовить рис"), hints)
        } finally {
            search.close()
            http.close()
        }
    }
}
