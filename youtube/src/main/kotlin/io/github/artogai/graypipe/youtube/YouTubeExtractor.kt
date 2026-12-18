package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.*
import com.metrolist.innertubex.extraction.*
import com.metrolist.innertubex.extraction.StreamResolveException.Reason
import io.github.artogai.graypipe.core.*
import io.github.artogai.graypipe.core.Extraction.Failure
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

class YouTubeExtractor : VideoExtractor {
    companion object {
        val visionOsDirect = ProfileId("visionos-direct")
        val iosProducerHls = ProfileId("ios-producer-hls")
        val playbackProfiles = listOf(visionOsDirect, iosProducerHls)
    }

    private val lock = Mutex()
    private val policy = ApiPolicy()
    private val http = HttpClient(OkHttp) {
        followRedirects = false
        engine {
            config {
                retryOnConnectionFailure(false)
                followRedirects(false)
                followSslRedirects(false)
                addInterceptor(policy)
            }
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 15_000
        }
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }
    private val tube = InnerTube(http)
    private val config = RemotePlayerConfigStore(httpClient = http, repository = PlayerConfigRepository.disabled())
    private val cipher = YouTubeCipherService(http, config)
    private val extractor = InnerTubeExtractor(YtConfigParserImpl(http, tube, config, cipherService = cipher), cipher, tube)

    override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
        require(maxHeight > 0)
        val client = when (profile) {
            visionOsDirect -> "VISIONOS"
            iosProducerHls -> "IOS_PRODUCER"
            else -> return Failure.UNSUPPORTED_PROFILE
        }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                if (policy.limited()) return@withLock Failure.RATE_LIMITED
                policy.begin()
                val result = attempt {
                    val hints = ContentHints(
                        wantVideo = true,
                        playbackClientOverrideId = client,
                        maxVideoHeight = maxHeight,
                    ).withStreamCapabilities(
                        allowHls = profile == iosProducerHls,
                        allowSabr = false,
                    )
                    extractor.extract(videoId.value, hints, audioQuality = AudioQuality.HIGH)
                        ?.let { if (profile == iosProducerHls) it.toHls(videoId) else it.toDirect(videoId) } ?: Failure.NO_STREAM
                }
                if (policy.received429) Failure.RATE_LIMITED else result
            }
        }
    }

    suspend fun close() = withContext(NonCancellable) {
        lock.withLock {
            try {
                cipher.dispose()
            } finally {
                tube.close()
                http.close()
            }
        }
    }
}

internal suspend fun attempt(block: suspend () -> Extraction): Extraction = try {
    withTimeoutOrNull(30_000) { block() } ?: Failure.NETWORK
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    when (e) {
        is IOException -> Failure.NETWORK
        is StreamResolveException -> when (e.reason) {
            Reason.NETWORK -> Failure.NETWORK
            Reason.AGE_RESTRICTED, Reason.EXPLICIT_UNSUPPORTED -> Failure.RESTRICTED
            Reason.UNAVAILABLE, Reason.NO_PLAYABLE_STREAM, Reason.NO_MUSIC_VIDEO -> Failure.NO_STREAM
            Reason.UNKNOWN -> Failure.UNKNOWN
        }
        else -> Failure.UNKNOWN
    }
}

internal fun ExtractedStream.toDirect(id: VideoId): Extraction {
    if (profileId != "VISIONOS__nopo") return Failure.PROFILE_MISMATCH
    val video = videoUrl
    val height = videoHeight
    if (videoId != id.value || video.isNullOrBlank() || audioUrl.isBlank() ||
        video == audioUrl || height == null || height <= 0
    ) return Failure.NO_STREAM
    return Extraction.Direct(
        id, YouTubeExtractor.visionOsDirect, video, audioUrl, headers.toMap(),
        height, availableVideoHeights.toList(), expiresAt,
        videoBytes = videoContentLengthBytes, audioBytes = contentLengthBytes,
    )
}

internal fun ExtractedStream.toHls(id: VideoId): Extraction {
    if (profileId != "IOS_PRODUCER__nopo") return Failure.PROFILE_MISMATCH
    if (videoId != id.value || !mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
        !audioUrl.startsWith("https://") || audioUrl != videoUrl
    ) return Failure.NO_STREAM
    return Extraction.Hls(id, YouTubeExtractor.iosProducerHls, audioUrl, headers.toMap(), expiresAt)
}
