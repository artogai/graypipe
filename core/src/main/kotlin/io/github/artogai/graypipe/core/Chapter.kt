package io.github.artogai.graypipe.core

data class Chapter(val startMs: Long, val title: String)

data class WatchInfo(
    val chapters: List<Chapter>,
    val channel: Channel?,
    val description: String?,
    val views: String?,
    val date: String?,
    val fullViews: String?,
    val fullDate: String?,
    val related: List<SearchVideo>,
)

fun interface WatchInfoProvider {
    suspend fun watchInfo(videoId: VideoId): WatchInfo?
}
