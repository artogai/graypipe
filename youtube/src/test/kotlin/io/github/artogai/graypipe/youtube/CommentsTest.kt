package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*

class CommentsTest {
    private val id = VideoId("abcdefghijk")
    private val creator = "UCabcdefghijklmnopqrstuv"

    private fun watch(section: String, panels: String = "") = """{"contents":{"twoColumnWatchNextResults":{
        "results":{"results":{"contents":[$section]}}}},"engagementPanels":[$panels]}"""

    @Test fun watchPageGivesTheFirstCursorAndCount() {
        val info = parseWatchInfo(watch(
            """{"itemSectionRenderer":{"targetId":"comments-section","contents":[{"continuationItemRenderer":{
                "continuationEndpoint":{"continuationCommand":{"token":"first"}}}}]}}""",
            """{"engagementPanelSectionListRenderer":{"panelIdentifier":"engagement-panel-comments-section",
                "header":{"engagementPanelTitleHeaderRenderer":{"title":{"runs":[{"text":"Comments"}]},
                "contextualInfo":{"runs":[{"text":"21k"}]}}}}}""",
        ), id)
        assertEquals(CommentsEntry("first", "21k"), info.comments)
    }

    @Test fun turnedOffCommentsKeepYouTubesMessage() {
        val info = parseWatchInfo(watch("""{"itemSectionRenderer":{"targetId":"comments-section","contents":[
            {"messageRenderer":{"text":{"runs":[{"text":"Comments are turned off. "},{"text":"Learn more"}]}}}]}}"""), id)
        assertEquals(CommentsEntry(null, message = "Comments are turned off. Learn more"), info.comments)
        assertNull(parseWatchInfo(watch(""), id).comments)
    }

    private fun entity(key: String, text: String, runs: String = "", replyLevel: Int = 0) = """
        {"entityKey":"$key","payload":{"commentEntityPayload":{"key":"$key",
          "properties":{"commentId":"$key-id","content":{"content":"$text","commandRuns":[$runs]},
            "publishedTime":"5 years ago (edited)","replyLevel":$replyLevel},
          "author":{"channelId":"$creator","displayName":"@author","isCreator":true,
            "avatarThumbnailUrl":"https://yt3.ggpht.com/ytc/abc=s8"},
          "toolbar":{"likeCountNotliked":"9.8k","replyCount":"320"}}}}"""

    @Test fun readsThreadsWithLinksRepliesAndNextPage() {
        val text = "See 1:37 and example.com and @friend"
        fun at(part: String) = text.indexOf(part)
        val runs = """
            {"startIndex":${at("1:37")},"length":4,"onTap":{"innertubeCommand":{"watchEndpoint":{"videoId":"abcdefghijk","startTimeSeconds":97}}}},
            {"startIndex":${at("example.com")},"length":11,"onTap":{"innertubeCommand":{"urlEndpoint":{
                "url":"https://www.youtube.com/redirect?event=comments&redir_token=t&q=https%3A%2F%2Fexample.com%2Fpage"}}}},
            {"startIndex":${at("@friend")},"length":7,"onTap":{"innertubeCommand":{"browseEndpoint":{"browseId":"UCbbbbbbbbbbbbbbbbbbbbbb"}}}}"""
        val body = """{"onResponseReceivedEndpoints":[
            {"reloadContinuationItemsCommand":{"continuationItems":[{"commentsHeaderRenderer":{}}]}},
            {"reloadContinuationItemsCommand":{"continuationItems":[
              {"commentThreadRenderer":{
                "commentViewModel":{"commentViewModel":{"commentKey":"one","toolbarStateKey":"state","pinnedText":"Pinned"}},
                "replies":{"commentRepliesRenderer":{
                  "contents":[{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"replies"}}}}],
                  "viewReplies":{"buttonRenderer":{"text":{"runs":[{"text":"320 replies"}]}}}}}}},
              {"commentThreadRenderer":{"commentViewModel":{"commentViewModel":{"commentKey":"two"}}}},
              {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"page2"}}}}
            ]}}],
            "frameworkUpdates":{"entityBatchUpdate":{"mutations":[
              ${entity("one", text, runs)},
              {"entityKey":"state","payload":{"engagementToolbarStateEntityPayload":{"heartState":"TOOLBAR_HEART_STATE_HEARTED"}}},
              ${entity("two", "Plain")}
            ]}}}"""
        val page = parseComments(body)
        assertEquals("page2", page.next)
        val (first, second) = page.comments
        assertEquals("@author", first.author)
        assertEquals(Channel(creator, "@author", "https://yt3.ggpht.com/ytc/abc=s88"), first.channel)
        assertEquals(text, first.text)
        assertEquals("5 years ago (edited)", first.time)
        assertEquals("9.8k", first.likes)
        assertEquals("320 replies", first.replies)
        assertEquals("replies", first.repliesFrom)
        assertTrue(first.pinned && first.hearted && first.byCreator)
        assertEquals(listOf(
            CommentLink(at("1:37"), at("1:37") + 4, CommentTarget.Watch(id, 97)),
            CommentLink(at("example.com"), at("example.com") + 11, CommentTarget.Web("https://example.com/page")),
            CommentLink(at("@friend"), at("@friend") + 7, CommentTarget.Author(Channel("UCbbbbbbbbbbbbbbbbbbbbbb", "@friend"))),
        ), first.links)
        assertEquals("Plain", second.text)
        assertNull(second.replies)
        assertFalse(second.pinned || second.hearted)
    }

    @Test fun replyPagesContinueThroughTheShowMoreButton() {
        val body = """{"onResponseReceivedEndpoints":[{"appendContinuationItemsAction":{"continuationItems":[
              {"commentViewModel":{"commentKey":"reply"}},
              {"continuationItemRenderer":{"button":{"buttonRenderer":{"command":{"continuationCommand":{"token":"more"}}}}}}
            ]}}],
            "frameworkUpdates":{"entityBatchUpdate":{"mutations":[${entity("reply", "A reply", replyLevel = 1)}]}}}"""
        val page = parseComments(body)
        assertEquals(listOf("A reply"), page.comments.map { it.text })
        assertEquals("more", page.next)
    }

    @Test fun commentsWithoutTheirEntitiesAreAFormatChange() {
        val body = """{"onResponseReceivedEndpoints":[{"appendContinuationItemsAction":{"continuationItems":[
              {"commentViewModel":{"commentKey":"missing"}}]}}]}"""
        assertFailsWith<IllegalArgumentException> { parseComments(body) }
    }
}
