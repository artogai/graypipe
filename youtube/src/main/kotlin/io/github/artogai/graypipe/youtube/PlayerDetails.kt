package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal class PlayerDetails(
    val audio: List<AudioTrack>,
    val captions: List<CaptionTrack>?,
    val storyboard: Storyboard?,
    val downloads: DownloadOptions? = null,
)

internal fun parsePlayerDetails(
    body: String,
    id: VideoId,
    av1: Boolean,
    captions: suspend (String) -> List<Caption>?,
    sheet: suspend (String) -> ByteArray?,
): PlayerDetails? {
    val root = Json.parseToJsonElement(body).jsonObject
    if (root["videoDetails"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content != id.value ||
        root["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.content != "OK"
    ) return null
    // A malformed optional section must not take down the other two.
    return PlayerDetails(
        audio = optional { parseAudioTracks(root, id) }.orEmpty(),
        captions = optional { parseCaptionTracks(root, id, captions) },
        storyboard = optional { parseStoryboard(root, id, sheet) },
        downloads = optional { parseDownloads(root, id, av1) },
    )
}

private inline fun <T> optional(parse: () -> T): T? = try {
    parse()
} catch (_: IllegalArgumentException) {
    null
}

// Share a single in-flight lookup with early menu taps. Never hold the API lock on a cache hit.
internal class PlayerDetailsCache(
    private val now: () -> Instant = { Clock.System.now() },
    private val load: suspend (VideoId) -> PlayerDetails?,
) {
    private val lock = Mutex()
    private var video: VideoId? = null
    private var value: PlayerDetails? = null
    private var until = Instant.DISTANT_PAST

    /** Store details parsed from a response fetched for playback. */
    suspend fun put(id: VideoId, details: PlayerDetails) = lock.withLock {
        video = id
        value = details
        until = minOf(now() + 30.minutes, details.audio.minOfOrNull { it.expiresAt } ?: Instant.DISTANT_FUTURE)
    }

    suspend fun get(id: VideoId): PlayerDetails? = lock.withLock {
        if (video == id && now() < until) return@withLock value
        val result = load(id)
        video = id
        value = result
        val ttl = if (result == null) 5.seconds else 30.minutes
        until = minOf(now() + ttl, result?.audio?.minOfOrNull { it.expiresAt } ?: Instant.DISTANT_FUTURE)
        result
    }

    suspend fun invalidate(id: VideoId) = lock.withLock {
        if (video == id) {
            value = null
            video = null
        }
    }
}
