package io.github.artogai.graypipe.youtube

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

// One worker per liveTest run. Count network exchanges, including redirects.
internal class LiveBudget(
    private val limit: Int = 40,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = Thread::sleep,
) : Interceptor {
    private var previous: Long? = null
    private var requests = 0
    @Volatile var stopped: String? = null
        private set

    @Synchronized
    override fun intercept(chain: Interceptor.Chain): Response {
        if (requests >= limit && stopped == null) stopped = "Live request budget exhausted ($limit)"
        stopped?.let { throw IOException(it) }
        previous?.let { start ->
            val wait = start + 1000 - now()
            if (wait > 0) sleep(wait)
        }
        if (chain.call().isCanceled()) throw IOException("Cancelled")
        previous = now()
        requests++
        return chain.proceed(chain.request()).also {
            if (it.code == 429) stopped = "HTTP 429 on request $requests. Stopping live checks."
        }
    }
}

@Tag("live")
@EnabledIfSystemProperty(named = "graypipe.live", matches = "true")
abstract class LiveChecks {
    companion object {
        internal val budget = LiveBudget()
        internal val media = OkHttpClient.Builder()
            .callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followSslRedirects(false)
            .addNetworkInterceptor(budget)
            .build()
    }

    private var started = false

    @BeforeEach
    fun skipAfterStop() {
        assumeTrue(budget.stopped == null, "Live traffic stopped")
        started = true
    }

    @AfterEach
    fun reportStop() {
        if (started) budget.stopped?.let { error(it) }
    }
}
