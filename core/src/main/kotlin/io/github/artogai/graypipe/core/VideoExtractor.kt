package io.github.artogai.graypipe.core

import kotlin.time.Instant

@JvmInline
value class ProfileId(val value: String)

fun interface VideoExtractor {
    suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction
}

sealed interface Extraction {
    sealed interface Source : Extraction {
        val videoId: VideoId
        val profile: ProfileId
        val headers: Map<String, String>
        val expiresAt: Instant?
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
    ) : Source

    class Hls(
        override val videoId: VideoId,
        override val profile: ProfileId,
        val manifestUrl: String,
        override val headers: Map<String, String>,
        override val expiresAt: Instant?,
    ) : Source

    enum class Failure : Extraction {
        UNSUPPORTED_PROFILE, PROFILE_MISMATCH, NO_STREAM, RESTRICTED, NETWORK, RATE_LIMITED, UNKNOWN
    }
}
