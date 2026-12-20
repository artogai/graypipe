package io.github.artogai.graypipe.core

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class CommentThreadTest {
    private fun comment(id: String) = Comment(id, "@$id", null, id, emptyList(), null, null)

    // The screen asks again only when something changes, so a page of repeats must not end a load.
    @Test
    fun aPageOfRepeatsContinuesToTheNextNewComments() = runBlocking {
        val pages = mapOf(
            "a" to CommentPage(listOf(comment("1")), "b"),
            "b" to CommentPage(listOf(comment("1")), "c"),
            "c" to CommentPage(emptyList(), "d"),
            "d" to CommentPage(listOf(comment("2")), null),
        )
        val thread = CommentThread("a")
        val provider = CommentProvider { pages.getValue(it) }
        thread.load(provider)
        thread.load(provider)
        assertEquals(listOf("1", "2"), thread.comments.map { it.id })
        assertEquals(null, thread.next)
    }
}
