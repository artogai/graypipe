package io.github.artogai.graypipe.youtube

import java.io.IOException
import kotlin.test.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class LiveBudgetTest {
    private var time = 0L
    private val starts = mutableListOf<Long>()
    private val budget = LiveBudget(2, { time }, { time += it })

    // Synthetic transport. Separate clients share the same run budget.
    private fun exchange(status: Int) {
        val client = OkHttpClient.Builder().addInterceptor(budget).addInterceptor { chain ->
            starts += time
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body("".toResponseBody()).build()
        }.build()
        client.newCall(Request.Builder().url("https://example.invalid").build()).execute().close()
    }

    @Test
    fun spacesAndLimitsRequestsAcrossClients() {
        exchange(200)
        time += 300
        exchange(200)
        assertFailsWith<IOException> { exchange(200) }
        assertEquals(listOf(0L, 1000L), starts)
        assertNotNull(budget.stopped)
    }

    @Test
    fun rateLimitStopsAllClientsForRestOfRun() {
        exchange(429)
        time += 120000
        assertFailsWith<IOException> { exchange(200) }
        assertEquals(listOf(0L), starts)
        assertContains(checkNotNull(budget.stopped), "429")
    }
}
