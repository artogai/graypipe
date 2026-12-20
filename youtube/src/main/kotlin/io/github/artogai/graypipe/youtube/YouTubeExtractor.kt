package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.*
import com.metrolist.innertubex.extraction.*
import com.metrolist.innertubex.extraction.StreamResolveException.Reason
import io.github.artogai.graypipe.core.*
import io.github.artogai.graypipe.core.Extraction.Failure
import io.ktor.client.HttpClient
import com.metrolist.innertubex.models.YouTubeClient
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.request.prepareGet
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class YouTubeExtractor internal constructor(private val networkGuard: okhttp3.Interceptor?) : VideoExtractor, WatchInfoProvider, ChapterProvider, AudioTrackProvider, CaptionProvider, StoryboardProvider {
    constructor() : this(null)

    companion object {
        val visionOsDirect = ProfileId("visionos-direct")
        val visionOsHls = ProfileId("visionos-hls")
        val iosProducerHls = ProfileId("ios-producer-hls")
        val samsungDirect = ProfileId("samsung-direct")
        val iosCombined = ProfileId("ios-combined")
        val visionSabr = ProfileId("visionos-sabr")
        val playbackProfiles = listOf(visionOsDirect, visionOsHls, iosProducerHls, samsungDirect, iosCombined, visionSabr)
    }

    private val lock = Mutex()
    // Only an explicit server deadline crosses component boundaries.
    private val deadline = java.util.concurrent.atomic.AtomicLong()
    private val policy = ApiPolicy(sharedDeadline = deadline)
    private val searchPolicy = ApiPolicy(sharedDeadline = deadline)
    private val feedPolicy = ApiPolicy(sharedDeadline = deadline)
    private val pool = okhttp3.ConnectionPool()

    // Discard stale sockets after a handover without resetting the API rate limiter.
    suspend fun discardIdleConnections() = withContext(Dispatchers.IO) { pool.evictAll() }

    private val http = HttpClient(OkHttp) {
        followRedirects = false
        engine {
            config {
                connectionPool(pool)
                retryOnConnectionFailure(false)
                followRedirects(false)
                followSslRedirects(false)
                addInterceptor(policy)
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
    private val searchHttp = lazy { auxiliaryClient(pool, searchPolicy, networkGuard) }
    private val feedHttp = lazy { auxiliaryClient(pool, feedPolicy, networkGuard) }
    private val auxiliary = lazy { auxiliaryClient(pool, policy, networkGuard) }
    private val discovery = lazy { YouTubeSearch(searchHttp.value, searchPolicy) }
    val search: SearchProvider get() = discovery.value
    private val feeds = lazy { YouTubeFeed(feedHttp.value, feedPolicy) }
    val subscriptions: ChannelSource get() = feeds.value
    private val tube = InnerTube(http)
    private val config = RemotePlayerConfigStore(httpClient = http, repository = PlayerConfigRepository.disabled())
    private val cipher = YouTubeCipherService(http, config)
    private val extractor = InnerTubeExtractor(YtConfigParserImpl(http, tube, config, cipherService = cipher), cipher, tube)

    override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
        require(maxHeight > 0)
        val client = when (profile) {
            visionOsDirect, visionOsHls -> "VISIONOS"
            iosProducerHls, iosCombined -> "IOS_PRODUCER"
            visionSabr -> "VISIONOS_SABR"
            samsungDirect -> "TVHTML5_SAMSUNG"
            else -> return Failure.UNSUPPORTED_PROFILE
        }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                if (policy.limited()) return@withLock Failure.RATE_LIMITED
                policy.begin()
                val result = attempt {
                    if (profile == visionOsHls) {
                        val body = playerDetails(videoId) ?: return@attempt Failure.NO_STREAM
                        return@attempt visionManifest(body, videoId)
                    }
                    val hints = ContentHints(
                        wantVideo = profile != iosCombined,
                        playbackClientOverrideId = client,
                        maxVideoHeight = maxHeight,
                    ).withStreamCapabilities(
                        allowHls = profile == iosProducerHls,
                        allowProgressive = profile == iosCombined,
                        allowSabr = profile == visionSabr,
                    )
                    val stream = extractor.extract(videoId.value, hints, audioQuality = AudioQuality.HIGH)
                        ?: return@attempt Failure.NO_STREAM
                    when (profile) {
                        visionSabr -> stream.toSegmented(videoId, auxiliary.value)
                        iosProducerHls -> stream.toHls(videoId)
                        iosCombined -> stream.toCombined(videoId)
                        else -> stream.toDirect(videoId, profile)
                    }
                }
                if (policy.received429) Failure.RATE_LIMITED else result
            }
        }
    }

    override suspend fun chapters(videoId: VideoId) = watchInfo(videoId)?.chapters.orEmpty()

    override suspend fun watchInfo(videoId: VideoId) = metadata {
        val response = tube.next(YouTubeClient.WEB, videoId = videoId.value)
        if (response.status.value == 200) parseWatchInfo(response.bodyAsText(), videoId) else null
    }

    private suspend fun playerDetails(videoId: VideoId): String? {
        val visitor = tube.fetchFreshVisitorData() ?: throw IOException("Visitor data unavailable")
        val response = tube.player(YouTubeClient.VISIONOS, videoId.value, requestVisitorData = visitor)
        return when (response.status.value) {
            200 -> response.bodyAsText()
            408, in 500..599 -> throw IOException("Transient player request failure")
            else -> null
        }
    }

    private val details: PlayerDetailsCache = PlayerDetailsCache { id ->
        metadata {
            val body = playerDetails(id) ?: return@metadata null
            parsePlayerDetails(body, id, { url ->
                loadCaptions(url).also { if (it == null) details.invalidate(id) }
            }, ::loadSheet)
        }
    }

    suspend fun invalidateDetails(videoId: VideoId) = details.invalidate(videoId)

    fun pauseForRateLimit(retryAfter: String?) = policy.pause(retryAfter)

    override suspend fun audioTracks(videoId: VideoId) = details.get(videoId)?.audio.orEmpty()

    override suspend fun captions(videoId: VideoId) = details.get(videoId)?.captions

    private suspend fun loadCaptions(url: String) = metadata {
        http.prepareGet(url).execute { response ->
            if (response.status.value != 200) return@execute null
            val bytes = response.bodyAsChannel().readBuffer(8_000_001L).readByteArray()
            if (bytes.size !in 1..8_000_000) return@execute null
            parseCaptions(bytes.decodeToString()).ifEmpty { null }
        }
    }

    override suspend fun storyboard(videoId: VideoId) = details.get(videoId)?.storyboard

    private suspend fun loadSheet(url: String) = metadata(timeoutMs = 3500) {
        http.prepareGet(url).execute { response ->
            if (response.status.value != 200) return@execute null
            response.bodyAsChannel().readBuffer(1_000_001L).readByteArray().takeIf { it.size in 1..1_000_000 }
        }
    }

    private suspend fun <T> metadata(timeoutMs: Long = 8_000, block: suspend () -> T?): T? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (policy.limited()) return@withLock null
            policy.begin()
            try {
                withTimeoutOrNull(timeoutMs) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
        }
    }

    suspend fun close() = withContext(NonCancellable) {
        lock.withLock {
            try {
                if (feeds.isInitialized()) feeds.value.close()
                if (discovery.isInitialized()) discovery.value.close()
                if (feedHttp.isInitialized()) feedHttp.value.close()
                if (searchHttp.isInitialized()) searchHttp.value.close()
                if (auxiliary.isInitialized()) auxiliary.value.close()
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

internal fun ExtractedStream.toDirect(id: VideoId, profile: ProfileId = YouTubeExtractor.visionOsDirect): Extraction {
    val expected = when (profile) {
        YouTubeExtractor.visionOsDirect -> "VISIONOS__nopo"
        YouTubeExtractor.samsungDirect -> "TVHTML5_SAMSUNG__nopo"
        else -> return Failure.UNSUPPORTED_PROFILE
    }
    if (profileId != expected) return Failure.PROFILE_MISMATCH
    val video = videoUrl
    val height = videoHeight
    if (videoId != id.value || video.isNullOrBlank() || audioUrl.isBlank() ||
        video == audioUrl || height == null || height <= 0
    ) return Failure.NO_STREAM
    // Live adaptive formats require segment sequencing, not byte-range file reads.
    if (listOf(video, audioUrl).any { url ->
            val parsed = url.toHttpUrlOrNull()
            parsed?.queryParameter("source") == "yt_live_broadcast" || parsed?.queryParameter("live") == "1"
        }) return Failure.NO_STREAM
    return Extraction.Direct(
        id, profile, video, audioUrl, headers.toMap(),
        height, availableVideoHeights.toList(), expiresAt,
        videoBytes = videoContentLengthBytes, audioBytes = contentLengthBytes,
        title = mediaMetadata?.title, author = mediaMetadata?.author,
    )
}

internal fun ExtractedStream.toHls(id: VideoId): Extraction {
    if (profileId != "IOS_PRODUCER__nopo") return Failure.PROFILE_MISMATCH
    if (videoId != id.value || !mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
        !audioUrl.startsWith("https://") || audioUrl != videoUrl
    ) return Failure.NO_STREAM
    return Extraction.Hls(id, YouTubeExtractor.iosProducerHls, audioUrl, headers.toMap(), expiresAt, mediaMetadata?.title, mediaMetadata?.author)
}

// iOS itag 18 carries both audio and video in the URL returned as the audio selection.
internal fun ExtractedStream.toCombined(id: VideoId): Extraction {
    if (profileId != "IOS_PRODUCER__nopo") return Failure.PROFILE_MISMATCH
    val url = audioUrl.toHttpUrlOrNull() ?: return Failure.NO_STREAM
    if (videoId != id.value || itag != 18 || mimeType?.substringBefore(';') != "video/mp4" ||
        !url.isHttps || url.port != 443 || !url.host.endsWith(".googlevideo.com") ||
        url.username.isNotEmpty() || url.password.isNotEmpty()
    ) return Failure.NO_STREAM
    return Extraction.Combined(id, YouTubeExtractor.iosCombined, audioUrl, headers.toMap(), contentLengthBytes,
        expiresAt, mediaMetadata?.title, mediaMetadata?.author)
}
