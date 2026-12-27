package io.github.artogai.graypipe.core

import kotlin.time.Instant

@JvmInline
value class ProfileId(val value: String)

fun interface VideoExtractor {
    suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction

    /** YouTube's own words, if it explained why the video failed to open. */
    fun refusal(videoId: VideoId): String? = null
}

sealed interface Extraction {
    sealed interface Source : Extraction {
        val videoId: VideoId
        val profile: ProfileId
        val headers: Map<String, String>
        val expiresAt: Instant?
        val title: String?
        val author: String?
    }

    // Keep signed URLs and headers out of generated string representations.
    class Direct(
        override val videoId: VideoId,
        override val profile: ProfileId,
        val videoUrl: String,
        val audioUrl: String,
        override val headers: Map<String, String>,
        val height: Int,
        val availableHeights: List<Int>,
        override val expiresAt: Instant?,
        val videoBytes: Long? = null,
        val audioBytes: Long? = null,
        override val title: String? = null,
        override val author: String? = null,
        val width: Int? = null,
    ) : Source

    class Segmented(
        override val videoId: VideoId,
        override val profile: ProfileId,
        val video: SegmentTrack,
        val audio: SegmentTrack,
        val durationMs: Long,
        val height: Int,
        val availableHeights: List<Int>,
        override val expiresAt: Instant?,
        override val title: String?,
        override val author: String?,
        val width: Int? = null,
    ) : Source {
        override val headers = emptyMap<String, String>()
    }

    class Combined(
        override val videoId: VideoId,
        override val profile: ProfileId,
        val url: String,
        override val headers: Map<String, String>,
        val bytes: Long?,
        override val expiresAt: Instant?,
        override val title: String?,
        override val author: String?,
    ) : Source

    class Hls(
        override val videoId: VideoId,
        override val profile: ProfileId,
        val manifestUrl: String,
        override val headers: Map<String, String>,
        override val expiresAt: Instant?,
        override val title: String? = null,
        override val author: String? = null,
        val live: Boolean = false,
    ) : Source

    enum class Failure : Extraction {
        UNSUPPORTED_PROFILE, PROFILE_MISMATCH, NO_STREAM, RESTRICTED, NETWORK, RATE_LIMITED, UNKNOWN,
        /** The stream is scheduled or has ended. Every client reports it offline. */
        UPCOMING,
    }
}
