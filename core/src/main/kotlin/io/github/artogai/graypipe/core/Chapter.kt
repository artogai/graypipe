package io.github.artogai.graypipe.core

data class Chapter(val startMs: Long, val title: String)

fun interface ChapterProvider {
    suspend fun chapters(videoId: VideoId): List<Chapter>
}
