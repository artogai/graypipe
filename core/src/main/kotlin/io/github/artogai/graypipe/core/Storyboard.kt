package io.github.artogai.graypipe.core

fun interface StoryboardProvider {
    suspend fun storyboard(videoId: VideoId): Storyboard?
}

data class PreviewFrame(val sheet: Int, val column: Int, val row: Int)

class Storyboard(val detail: PreviewGrid, val overview: PreviewGrid?)

class PreviewGrid(
    val width: Int,
    val height: Int,
    private val count: Int,
    private val columns: Int,
    private val rows: Int,
    private val intervalMs: Long,
    val loadSheet: suspend (Int) -> ByteArray?,
) {
    init {
        require(width > 0 && height > 0 && count > 0 && intervalMs > 0)
        require(columns > 0 && rows > 0 && columns.toLong() * rows <= Int.MAX_VALUE)
    }

    fun frameAt(positionMs: Long): PreviewFrame {
        val index = (positionMs / intervalMs).coerceIn(0, count - 1L).toInt()
        return PreviewFrame(index / (columns * rows), index % columns, index / columns % rows)
    }
}
