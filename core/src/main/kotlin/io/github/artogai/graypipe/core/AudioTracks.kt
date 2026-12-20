package io.github.artogai.graypipe.core

import kotlin.time.Instant

// Keep temporary playback URLs and request headers out of generated string representations.
class AudioTrack(
    val id: String,
    val name: String,
    val url: String,
    val bytes: Long?,
    val headers: Map<String, String>,
    val expiresAt: Instant,
)

fun interface AudioTrackProvider {
    /** Null when the lookup failed, empty when the video has no alternate audio. */
    suspend fun audioTracks(videoId: VideoId): List<AudioTrack>?
}
