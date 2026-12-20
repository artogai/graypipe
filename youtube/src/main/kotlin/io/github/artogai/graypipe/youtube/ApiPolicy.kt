package io.github.artogai.graypipe.youtube

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Interceptor
import okhttp3.Response

// InnerTubeX creates isolated Ktor clients sharing only the engine.
internal class ApiPolicy(
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val sharedDeadline: AtomicLong = AtomicLong(),
) : Interceptor {
    private var nextStart = 0L
    private var blockedUntil = 0L
    private var remaining = 0
    private var strikes = 0
    @Volatile var received429 = false
        private set

    @Synchronized
    fun begin() {
        remaining = 12
        received429 = false
    }

    @Synchronized
    fun rateLimitUntil() = maxOf(blockedUntil, sharedDeadline.get())

    fun limited() = now() < rateLimitUntil()

    @Synchronized
    internal fun reserve() {
        if (limited() || remaining <= 0) throw IOException("API request paused")
        remaining--
        val wait = (nextStart - now()).coerceAtMost(250)
        if (wait > 0) {
            try {
                sleep(wait)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("API request interrupted", e)
            }
        }
        if (limited()) throw IOException("API request paused")
        nextStart = now() + 250
    }

    @Synchronized
    internal fun pause(retryAfter: String?) {
        received429 = true
        remaining = 0
        val time = now()
        val seconds = retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
        val deadline = when {
            seconds != null -> time + seconds.coerceAtMost((Long.MAX_VALUE - time) / 1000) * 1000
            retryAfter != null -> try {
                ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                null
            }
            else -> null
        }
        if (deadline == null) {
            // Without a deadline, back off longer while limits repeat: 1, 5, 15, then 60 minutes.
            // An hour without limits after the last pause starts over. Successful responses cannot reset
            // it, because Atom feeds and visitor requests succeed while browse or player stay limited.
            if (time - blockedUntil > 60 * 60_000L) strikes = 0
            val minutes = longArrayOf(1, 5, 15, 60)[strikes.coerceAtMost(3)]
            strikes++
            blockedUntil = maxOf(blockedUntil, time + minutes * 60_000)
        } else {
            sharedDeadline.updateAndGet { maxOf(it, deadline, time + 1000) }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        reserve()
        if (chain.call().isCanceled()) throw IOException("Cancelled")
        val response = chain.proceed(chain.request())
        if (response.code == 429) {
            pause(response.header("Retry-After"))
            response.close()
            throw IOException("API rate limited")
        }
        return response
    }
}

/**
 * The identity of requests that do not act as a specific YouTube client: Atom feeds, captions,
 * storyboards and images. Like NewPipe, present a desktop browser, here the one InnerTubeX uses for
 * its WEB client, so library updates keep the version current. Client requests keep their own agent.
 */
object BrowserIdentity {
    val userAgent: String = com.metrolist.innertubex.models.YouTubeClient.WEB.userAgent

    val interceptor = Interceptor { chain ->
        val request = chain.request()
        val agent = request.header("User-Agent")
        // Ktor and OkHttp add their own names when nobody set an agent.
        val generic = agent == null || agent.startsWith("ktor", ignoreCase = true) || agent.startsWith("okhttp/")
        if (!generic) chain.proceed(request)
        else chain.proceed(request.newBuilder().header("User-Agent", userAgent).build())
    }
}

/** Shared transport settings. Each client adds its own throttling interceptor. */
internal fun youtubeClient(pool: ConnectionPool, networkGuard: Interceptor?, interceptor: Interceptor?) = HttpClient(OkHttp) {
    followRedirects = false
    engine {
        config {
            connectionPool(pool)
            retryOnConnectionFailure(false)
            followRedirects(false)
            followSslRedirects(false)
            addInterceptor(BrowserIdentity.interceptor)
            interceptor?.let { addInterceptor(it) }
            networkGuard?.let { addNetworkInterceptor(it) }
        }
    }
    install(HttpTimeout) {
        requestTimeoutMillis = 20_000
        connectTimeoutMillis = 10_000
        socketTimeoutMillis = 15_000
    }
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
}

// Library helpers and discovery do not pace requests. They honour and report rate limits only.
internal fun auxiliaryClient(pool: ConnectionPool, policy: ApiPolicy, networkGuard: Interceptor?) =
    youtubeClient(pool, networkGuard) { chain ->
        if (policy.limited()) throw ApiRateLimit()
        val response = chain.proceed(chain.request())
        if (response.code == 429) {
            policy.pause(response.header("Retry-After"))
            response.close()
            throw ApiRateLimit()
        }
        response
    }

internal class ApiRateLimit : IOException("API rate limited")
