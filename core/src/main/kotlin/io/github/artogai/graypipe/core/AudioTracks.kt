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
    /** The track Direct sources play, as opposed to a dub. */
    val original: Boolean = false,
) {
    /** YouTube track IDs start with the language, as in "en-US.4" or "ru.3". */
    val language get() = id.substringBefore('.').substringBefore('-').lowercase()
}

/** A dub in [language], unless the original is already in that language. */
fun localDub(tracks: List<AudioTrack>, language: String): AudioTrack? {
    // Java's Locale still returns the withdrawn codes for Hebrew, Indonesian and Yiddish.
    val code = when (val lower = language.lowercase()) { "iw" -> "he"; "in" -> "id"; "ji" -> "yi"; else -> lower }
    val local = tracks.filter { it.language == code }
    return if (local.any { it.original }) null else local.firstOrNull()
}

fun interface AudioTrackProvider {
    /** Null when the lookup failed, empty when the video has no alternate audio. */
    suspend fun audioTracks(videoId: VideoId): List<AudioTrack>?
}
