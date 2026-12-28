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

class YouTubeExtractor internal constructor(
    private val networkGuard: okhttp3.Interceptor?,
    private val region: () -> SearchRegion = { SearchRegion() },
    /** Whether the device can write AV1 into a file. */
    private val av1: Boolean = true,
) : VideoCatalog {
    constructor(region: () -> SearchRegion = { SearchRegion() }, av1: Boolean = true) : this(null, region, av1)

    internal enum class Delivery { DIRECT, VISION_MANIFEST, HLS, COMBINED, SABR }

    /** One row per playback profile: the library client and how its response becomes a source. */
    internal class ProfileSpec(val client: String, val delivery: Delivery) {
        // The library tags the profile it actually used. A mismatch means it silently fell back.
        val libraryProfile get() = "${client}__nopo"
    }

    companion object {
        val visionOsDirect = ProfileId("visionos-direct")
        val visionOsHls = ProfileId("visionos-hls")
        val iosProducerHls = ProfileId("ios-producer-hls")
        val samsungDirect = ProfileId("samsung-direct")
        val iosCombined = ProfileId("ios-combined")
        val visionSabr = ProfileId("visionos-sabr")
        internal val specs = linkedMapOf(
            visionOsDirect to ProfileSpec("VISIONOS", Delivery.DIRECT),
            visionOsHls to ProfileSpec("VISIONOS", Delivery.VISION_MANIFEST),
            iosProducerHls to ProfileSpec("IOS_PRODUCER", Delivery.HLS),
            samsungDirect to ProfileSpec("TVHTML5_SAMSUNG", Delivery.DIRECT),
            iosCombined to ProfileSpec("IOS_PRODUCER", Delivery.COMBINED),
            visionSabr to ProfileSpec("VISIONOS_SABR", Delivery.SABR),
        )
        val playbackProfiles = specs.keys.toList()
    }

    private val lock = Mutex()
    // Only an explicit server deadline crosses component boundaries.
    private val deadline = java.util.concurrent.atomic.AtomicLong()
    private val policy = ApiPolicy(sharedDeadline = deadline)
    private val searchPolicy = ApiPolicy(sharedDeadline = deadline)
    private val feedPolicy = ApiPolicy(sharedDeadline = deadline)
    private val pool = okhttp3.ConnectionPool()

    // Discard stale sockets after a handover without resetting the API rate limiter.
    override suspend fun discardIdleConnections() = withContext(Dispatchers.IO) { pool.evictAll() }

    private val http = youtubeClient(pool, networkGuard, policy)
    // Preview sheets are static images. Keep them out of the extraction lock and the API call budget.
    private val images = lazy { youtubeClient(pool, networkGuard, null) }
    private val searchHttp = lazy { auxiliaryClient(pool, searchPolicy, networkGuard) }
    private val feedHttp = lazy { auxiliaryClient(pool, feedPolicy, networkGuard) }
    private val auxiliary = lazy { auxiliaryClient(pool, policy, networkGuard) }
    private val discovery = lazy { YouTubeSearch(searchHttp.value, searchPolicy, region) }
    override val search: SearchProvider get() = discovery.value
    override val comments: CommentProvider get() = discovery.value
    private val feeds = lazy { YouTubeFeed(feedHttp.value, feedPolicy, region = region) }
    override val subscriptions: ChannelSource get() = feeds.value
    private val tube = InnerTube(http)
    // The watch page follows the chosen language. Requests for playback keep the default one.
    private val pages = InnerTube(http)
    private val config = RemotePlayerConfigStore(httpClient = http, repository = PlayerConfigRepository.disabled())
    private val cipher = YouTubeCipherService(http, config)
    private val extractor = InnerTubeExtractor(YtConfigParserImpl(http, tube, config, cipherService = cipher), cipher, tube)

    override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
        require(maxHeight > 0)
        val spec = specs[profile] ?: return Failure.UNSUPPORTED_PROFILE
        var manifestBody: String? = null
        return withContext(Dispatchers.IO) {
            lock.withLock {
                if (policy.limited()) return@withLock Failure.RATE_LIMITED
                policy.begin()
                val result = attempt {
                    if (spec.delivery == Delivery.VISION_MANIFEST) {
                        val body = playerDetails(videoId) ?: return@attempt Failure.NO_STREAM
                        manifestBody = body
                        return@attempt visionManifest(body, videoId, labelled(""))
                    }
                    val hints = ContentHints(
                        wantVideo = spec.delivery != Delivery.COMBINED,
                        playbackClientOverrideId = spec.client,
                        maxVideoHeight = maxHeight,
                    ).withStreamCapabilities(
                        allowHls = spec.delivery == Delivery.HLS,
                        allowProgressive = spec.delivery == Delivery.COMBINED,
                        allowSabr = spec.delivery == Delivery.SABR,
                    )
                    val stream = extractor.extract(videoId.value, hints, audioQuality = AudioQuality.HIGH)
                        ?: return@attempt Failure.NO_STREAM
                    when (spec.delivery) {
                        Delivery.SABR -> stream.toSegmented(videoId, auxiliary.value)
                        Delivery.HLS -> stream.toHls(videoId)
                        Delivery.COMBINED -> stream.toCombined(videoId)
                        Delivery.DIRECT, Delivery.VISION_MANIFEST -> stream.toDirect(videoId, profile)
                    }
                }
                if (policy.received429) Failure.RATE_LIMITED else result
            }.also { result ->
                // The same VisionOS response feeds the menus and preview. Seed outside the API lock,
                // because a concurrent cache load holds the cache lock while waiting for it.
                val body = manifestBody
                if (result is Extraction.Hls && !result.live && body != null) {
                    runCatching { parseDetails(body, videoId) }.getOrNull()?.let { details.put(videoId, it) }
                }
            }
        }
    }

    // The library keeps the player code and its settings, so later videos skip these requests. The lock
    // makes a video opened meanwhile wait instead of loading them twice, so allow as long as a video gets.
    override suspend fun prewarm() {
        metadata(30_000) { logged("prewarm") { extractor.prewarm() } }
    }

    private val answers = PlayerAnswers()

    override fun refusal(videoId: VideoId) = answers[videoId]?.refusal

    override suspend fun watchInfo(videoId: VideoId) = metadata {
        logged("next watch") { note ->
            pages.visitorData = tube.visitorData
            pages.locale = tube.locale.copy(hl = region().hl)
            val response = pages.next(YouTubeClient.WEB, videoId = videoId.value)
            note.status = response.status.value
            if (response.status.value == 200) parseWatchInfo(note.body(response), videoId) else null
        }
    }?.let { info -> info.original(answers[videoId]?.description, videoId) }

    // Reuse the session's visitor. A fresh identity for every video costs a request and looks
    // like many new visitors from one address. Refresh it only for a bot check.
    private suspend fun playerDetails(videoId: VideoId): String? {
        for (fresh in listOf(false, true)) {
            val visitor = (if (fresh) tube.fetchFreshVisitorData() else tube.fetchFreshVisitorData(tube.sessionSnapshot()))
                ?: throw IOException("Visitor data unavailable")
            val body = logged("player client=visionos") { note ->
                val response = tube.player(YouTubeClient.VISIONOS, videoId.value, requestVisitorData = visitor)
                note.status = response.status.value
                when (response.status.value) {
                    200 -> note.body(response)
                    408, in 500..599 -> throw IOException("Transient player request failure")
                    else -> null
                }
            }
            if (!fresh && body != null && asksForFreshVisitor(body)) {
                Diagnostics.info("extract", labelled("visitor refresh after sign-in request"))
                continue
            }
            answers.put(videoId, body)
            return body
        }
        return null
    }

    private fun parseDetails(body: String, id: VideoId) = parsePlayerDetails(body, id, av1, { url ->
        loadCaptions(url).also { if (it == null) details.invalidate(id) }
    }, ::loadSheet)

    private val details: PlayerDetailsCache = PlayerDetailsCache { id ->
        metadata { parseDetails(playerDetails(id) ?: return@metadata null, id) }
    }

    override suspend fun invalidateDetails(videoId: VideoId) = details.invalidate(videoId)

    override fun pauseForRateLimit(retryAfter: String?) = policy.pause(retryAfter)

    override suspend fun audioTracks(videoId: VideoId) = details.get(videoId)?.audio

    override suspend fun captions(videoId: VideoId) = details.get(videoId)?.captions

    private suspend fun loadCaptions(url: String) = metadata {
        logged("captions") { note ->
            http.prepareGet(url).execute { response ->
                note.status = response.status.value
                if (response.status.value != 200) return@execute null
                val bytes = response.bodyAsChannel().readBuffer(8_000_001L).readByteArray()
                if (bytes.size !in 1..8_000_000) return@execute null
                parseCaptions(bytes.decodeToString()).ifEmpty { null }
            }
        }
    }

    override suspend fun storyboard(videoId: VideoId) = details.get(videoId)?.storyboard

    override suspend fun downloads(videoId: VideoId, fresh: Boolean): DownloadOptions? {
        if (fresh) details.invalidate(videoId)
        return details.get(videoId)?.downloads
    }

    // Media servers have their own limits, so this stays out of the extraction lock and the API call budget.
    override suspend fun read(file: MediaFile, from: Long, length: Int) =
        withContext(Dispatchers.IO) { readRange(images.value, file, from, length) }

    private suspend fun loadSheet(url: String) = fetchImage(images.value, url)

    private suspend fun <T> metadata(timeoutMs: Long = 8_000, block: suspend () -> T?): T? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (policy.limited()) return@withLock null
            policy.begin()
            try {
                withTimeoutOrNull(timeoutMs) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e !is java.io.IOException) Diagnostics.warnOnce("metadata", "Lookup failed", e)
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
                if (images.isInitialized()) images.value.close()
                cipher.dispose()
            } finally {
                tube.close()
                pages.close()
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
        is StreamResolveException -> {
            // Record why YouTube refused, per client. Outcomes carry playability status and reason, not links.
            Diagnostics.warn("extract", labelled("refused reason=${e.reason} " + e.diagnostics?.attempts.orEmpty()
                .joinToString(" ") { "${it.clientName}=${sanitize(it.outcome).take(120)}" }))
            val offline = e.diagnostics?.attempts.orEmpty().any { it.outcome == "playability:LIVE_STREAM_OFFLINE" }
            if (offline) Failure.UPCOMING else when (e.reason) {
                Reason.NETWORK -> Failure.NETWORK
                Reason.AGE_RESTRICTED, Reason.EXPLICIT_UNSUPPORTED -> Failure.RESTRICTED
                // The library also reports client-specific blocks such as "not available on this app"
                // as unavailable, so another profile may still play the video.
                Reason.UNAVAILABLE, Reason.NO_PLAYABLE_STREAM, Reason.NO_MUSIC_VIDEO -> Failure.NO_STREAM
                Reason.UNKNOWN -> Failure.UNKNOWN.also { Diagnostics.warnOnce("extract", "Unknown resolve failure", e) }
            }
        }
        else -> Failure.UNKNOWN.also { Diagnostics.warnOnce("extract", "Unexpected extraction error", e) }
    }
}

internal fun ExtractedStream.toDirect(id: VideoId, profile: ProfileId = YouTubeExtractor.visionOsDirect): Extraction {
    val spec = YouTubeExtractor.specs[profile]?.takeIf { it.delivery == YouTubeExtractor.Delivery.DIRECT }
        ?: return Failure.UNSUPPORTED_PROFILE
    if (profileId != spec.libraryProfile) return Failure.PROFILE_MISMATCH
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
        title = mediaMetadata?.title, author = mediaMetadata?.author, width = videoWidth,
    )
}

internal fun ExtractedStream.toHls(id: VideoId): Extraction {
    if (profileId != YouTubeExtractor.specs.getValue(YouTubeExtractor.iosProducerHls).libraryProfile) return Failure.PROFILE_MISMATCH
    if (videoId != id.value || !mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
        !audioUrl.startsWith("https://") || audioUrl != videoUrl
    ) return Failure.NO_STREAM
    return Extraction.Hls(id, YouTubeExtractor.iosProducerHls, audioUrl, headers.toMap(), expiresAt, mediaMetadata?.title, mediaMetadata?.author)
}

// iOS itag 18 carries both audio and video in the URL returned as the audio selection.
internal fun ExtractedStream.toCombined(id: VideoId): Extraction {
    if (profileId != YouTubeExtractor.specs.getValue(YouTubeExtractor.iosCombined).libraryProfile) return Failure.PROFILE_MISMATCH
    val url = audioUrl.toHttpUrlOrNull() ?: return Failure.NO_STREAM
    if (videoId != id.value || itag != 18 || mimeType?.substringBefore(';') != "video/mp4" ||
        !url.isHttps || url.port != 443 || !url.host.endsWith(".googlevideo.com") ||
        url.username.isNotEmpty() || url.password.isNotEmpty()
    ) return Failure.NO_STREAM
    return Extraction.Combined(id, YouTubeExtractor.iosCombined, audioUrl, headers.toMap(), contentLengthBytes,
        expiresAt, mediaMetadata?.title, mediaMetadata?.author)
}

/** A sign-in request that a new visitor can answer. Age gates also say LOGIN_REQUIRED but stay closed. */
internal fun asksForFreshVisitor(body: String): Boolean {
    val status = try {
        kotlinx.serialization.json.Json.parseToJsonElement(body)
            .let { it as? kotlinx.serialization.json.JsonObject }?.get("playabilityStatus")
            as? kotlinx.serialization.json.JsonObject
    } catch (_: kotlinx.serialization.SerializationException) {
        null
    } ?: return false
    fun text(key: String) = (status[key] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
    return text("status") == "LOGIN_REQUIRED" && "not a bot" in text("reason").lowercase()
}
