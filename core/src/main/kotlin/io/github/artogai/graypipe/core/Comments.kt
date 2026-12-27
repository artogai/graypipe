package io.github.artogai.graypipe.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** What the watch page knows about comments before they are opened. */
data class CommentsEntry(
    /** Opaque cursor of the first page. Null when comments are off. */
    val first: String?,
    /** YouTube's explanation when comments are off. */
    val message: String? = null,
)

/** Where a link in a comment or a description leads. */
sealed interface TextTarget {
    /** A video, maybe within a playlist. Seconds are set for timestamps, except for 0:00. */
    data class Watch(val video: VideoId, val seconds: Int?, val playlist: String? = null) : TextTarget
    data class Web(val url: String) : TextTarget
    data class Author(val channel: Channel) : TextTarget
}

data class TextLink(val start: Int, val end: Int, val target: TextTarget)

data class Comment(
    val id: String,
    val author: String,
    val channel: Channel?,
    val text: String,
    val links: List<TextLink>,
    val time: String?,
    val likes: String?,
    /** YouTube's label, for example "320 replies". */
    val replies: String? = null,
    /** Opaque cursor of the first reply page. */
    val repliesFrom: String? = null,
    val pinned: Boolean = false,
    val hearted: Boolean = false,
    val byCreator: Boolean = false,
)

data class CommentPage(val comments: List<Comment>, val next: String?)

fun interface CommentProvider {
    /** Throws [SearchFailure]. */
    suspend fun comments(cursor: String): CommentPage
}

// One instance per comment list or reply thread. Call from a single UI thread.
class CommentThread(private val first: String) {
    private val seen = mutableSetOf<String>()
    var comments: List<Comment> = emptyList()
        private set
    var next: String? = first
        private set
    val started get() = first in seen
    private var fetching = false

    suspend fun load(provider: CommentProvider) {
        if (fetching) return
        fetching = true
        try {
            // A page of repeats or an empty one changes nothing on screen, so nothing would ask again.
            repeat(4) {
                val cursor = next ?: return
                val before = comments.size
                val page = provider.comments(cursor)
                currentCoroutineContext().ensureActive()
                seen += cursor
                comments = (comments + page.comments).distinctBy { it.id }
                next = page.next?.takeUnless { it in seen }
                if (comments.size > before) return
            }
        } finally {
            fetching = false
        }
    }
}
