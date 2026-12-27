package io.github.artogai.graypipe.core

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow

/** A playlist that next and previous follow. The page that lists it owns the loaded videos, so both share requests. */
interface PlayQueue {
    val playlist: Playlist
    val pages: StateFlow<SearchPage?>
    /** Load the next page, unless one is loading already. The job ends with the load, also when it fails. */
    fun request(): Job
}

/** The current video within [queue]. [size] counts the loaded videos, [more] tells that others follow. */
data class QueuePlace(
    val queue: PlayQueue, val number: Int, val size: Int, val more: Boolean,
    val previous: SearchVideo?, val next: SearchVideo?,
    /** How many loaded videos after this one can play. */
    val ahead: Int,
) {
    /** Few are left, so the next page is needed soon. */
    val short get() = more && ahead < 3
}

internal fun PlayQueue.place(id: VideoId): QueuePlace? {
    val page = pages.value ?: return null
    val videos = page.items.filterIsInstance<SearchVideo>()
    val index = videos.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    val after = videos.drop(index + 1).filter { !it.locked }
    return QueuePlace(this, index + 1, videos.size, page.next != null,
        videos.take(index).lastOrNull { !it.locked }, after.firstOrNull(), after.size)
}
