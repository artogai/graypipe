package io.github.artogai.graypipe.core

fun interface CaptionProvider {
    suspend fun captions(videoId: VideoId): List<CaptionTrack>?
}

class CaptionTrack(
    val id: String,
    val label: String,
    val automatic: Boolean,
    val load: suspend () -> List<Caption>?,
)

data class Caption(val startMs: Long, val endMs: Long, val text: String)

fun List<Caption>.captionAt(ms: Long): Caption? {
    val index = binarySearchBy(ms) { it.startMs }
    return getOrNull(if (index >= 0) index else -index - 2)?.takeIf { ms < it.endMs }
}
