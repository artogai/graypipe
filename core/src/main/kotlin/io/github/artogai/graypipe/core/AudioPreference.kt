package io.github.artogai.graypipe.core

/** A manifest may identify the original, a default rendition, or neither. */
data class AudioRendition(
    val original: Boolean,
    val dubbed: Boolean,
    val main: Boolean,
    val default: Boolean,
)

fun preferredRendition(tracks: List<AudioRendition>): Int? =
    tracks.indices.maxByOrNull { index ->
        val track = tracks[index]
        when {
            track.original -> 4
            track.dubbed -> 0
            track.main -> 3
            track.default -> 2
            else -> 1
        }
    }
