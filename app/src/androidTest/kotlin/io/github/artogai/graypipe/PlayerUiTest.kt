package io.github.artogai.graypipe

import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.*
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.media3.common.C
import androidx.lifecycle.Lifecycle
import org.junit.*
import org.junit.Assert.*
import androidx.media3.ui.R as MediaR
import io.github.artogai.graypipe.core.ChannelTab
import androidx.compose.ui.semantics.SemanticsProperties

@UnstableApi
class PlayerUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val activity get() = ui.activity
    private val view get() = activity.findViewById<View>(R.id.player_footer)?.let { footer ->
        generateSequence(footer.parent) { it.parent }.filterIsInstance<PlayerView>().first()
    }

    private fun until(condition: () -> Boolean) = ui.waitUntil(12_000) { ui.runOnUiThread(condition) }

    private fun visible(text: String): SemanticsNodeInteraction {
        val node = ui.onNodeWithText(text)
        ui.waitUntil(10_000) { node.isDisplayed() }
        return node
    }

    @Before fun portrait() = rotate(false)

    @After fun closePlayer() {
        ui.runOnIdle { if (view != null) activity.onBackPressedDispatcher.onBackPressed() }
    }

    private fun rotate(wide: Boolean) {
        ui.runOnUiThread {
            activity.requestedOrientation = if (wide) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        until { activity.window.decorView.run { height > 0 && (width > height) == wide } }
        ui.waitForIdle()
    }

    private fun search() {
        val button = ui.onNodeWithContentDescription("Search YouTube")
        ui.waitUntil(10_000) { button.isDisplayed() }
        button.performClick()
        ui.onNode(hasSetTextAction()).performTextInput("orb")
        visible("orbit").performClick()
        visible("Orbit lesson 1")
    }

    private fun playVideo(title: String) {
        // Tap the thumbnail. The channel name has its own click target near the middle of the row.
        visible(title).performTouchInput { click(Offset(width * .2f, centerY)) }
    }

    private fun open(): Player {
        search()
        playVideo("Orbit lesson 1")
        visible("Recommended")
        // Wait for the first decoded frame and post-start metadata before pausing for screenshots.
        visible("Orbit lesson 2")
        until { view?.player?.let { it.isPlaying && it.currentPosition >= 250 } == true }
        return ui.runOnIdle {
            val player = view!!.player!!
            player.pause()
            player.seekTo(5_000)
            view!!.showController()
            player
        }.also { player -> until { player.playbackState == Player.STATE_READY } }
    }

    @Test fun channelSubscriptionPopulatesFeed() {
        search()
        ui.onAllNodesWithText("Orbit Lab").onFirst().performClick()
        visible("Subscribe").performClick()
        visible("Subscribed")
        repeat(2) { ui.onNodeWithContentDescription("Back").performClick() }
        visible("Subscriptions")
        visible("Orbit lesson 1")
        visible("Subscriptions").performClick()
        visible("Your channels")
        ui.onAllNodesWithText("Orbit Lab").onLast().performClick()
        visible("Subscribed").performClick()
        visible("Unsubscribe").performClick()
        visible("Subscribe")
    }

    @Test fun searchLoadsMoreWhileScrolling() {
        search()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(10)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Orbit lesson 13"))
        visible("Orbit lesson 13")
    }

    @Test fun rotationKeepsSeekBarVisibleAndTouchable() {
        val player = open()
        for (wide in listOf(false, true, false)) {
            val frame = Rect()
            rotate(wide)
            onView(withId(MediaR.id.exo_progress)).check(matches(isDisplayed()))
            ui.runOnIdle {
                val surface = view!!
                assertSame(player, surface.player)
                val bar = surface.findViewById<View>(MediaR.id.exo_progress)
                val bounds = Rect()
                assertTrue(bar.getGlobalVisibleRect(bounds))
                surface.getGlobalVisibleRect(frame)
                val density = bar.resources.displayMetrics.density
                assertEquals("Bottom gap in dp", 24f, (frame.bottom - bounds.centerY()) / density, 2f)
                assertTrue("Clipped seek target", bounds.height() >= 36 * density)
            }
            checkPlayerScreenshot(frame, wide)
            if (wide) {
                onView(withId(MediaR.id.exo_progress)).perform(click())
                until { player.currentPosition in 9_500..10_500 }
                ui.runOnIdle { player.seekTo(5_000) }
                until { player.playbackState == Player.STATE_READY }
            }
        }
        onView(withId(MediaR.id.exo_progress)).perform(click())
        until { player.currentPosition in 9_500..10_500 }
    }

    @Test fun minimizeAndExpandRetainSession() {
        val player = open()
        onView(withId(R.id.mute)).perform(click())
        until { player.volume == 0f }
        onView(isAssignableFrom(PlayerView::class.java)).perform(swipeDown())
        val close = ui.onNodeWithContentDescription("Close video")
        ui.waitUntil(5_000) { close.isDisplayed() }
        ui.onNodeWithContentDescription("Play video").performClick()
        until { player.isPlaying }
        ui.onNodeWithContentDescription("Pause").performClick()
        until { !player.isPlaying }
        close.performTouchInput { swipe(center, center.copy(y = centerY - height * 6)) }
        visible("Recommended")
        ui.runOnIdle {
            assertSame(player, view!!.player)
            assertTrue(player.currentPosition >= 5_000)
            assertEquals(0f, player.volume)
        }
    }

    @Test fun forbiddenMediaRestoresPositionWithoutLosingDetails() {
        val player = open()
        visible("Orbit lesson 1").performClick()
        visible("Local flight notes")
        val resume = kotlinx.coroutines.CompletableDeferred<Unit>()
        LocalPlayback.refresh = resume
        try {
            ui.runOnIdle {
                player.stop()
                LocalPlayback.forbidden.set(true)
                player.prepare()
            }
            visible("Restoring playback…")
            visible("Local flight notes")
        } finally {
            resume.complete(Unit)
            LocalPlayback.refresh = null
            LocalPlayback.forbidden.set(false)
        }
        until { view?.player?.let { it !== player && it.playbackState == Player.STATE_READY } == true }
        ui.runOnIdle {
            val replacement = view!!.player!!
            assertEquals(5_000L, replacement.currentPosition)
            assertFalse(replacement.playWhenReady)
        }
        visible("Local flight notes")
    }

    @Test fun recommendationOpensAnotherVideo() {
        val first = open()
        playVideo("Orbit lesson 2")
        until { view?.player?.let { it !== first && it.isPlaying } == true }
        visible("Recommended")
        ui.runOnIdle { assertEquals("Orbit lesson 2", view!!.player!!.mediaMetadata.title.toString()) }
    }

    @Test fun channelTabsLoadOnDemandAndRememberScroll() {
        search()
        browseCalls.clear()
        ui.onAllNodesWithText("Orbit Lab").onFirst().performClick()
        visible("Videos").assertIsSelected()
        visible("Orbit lesson 1")
        ui.waitForIdle()
        assertEquals(listOf(ChannelTab.VIDEOS), browseCalls.toList())
        val list = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        list.performScrollToIndex(9)
        list.performScrollToNode(hasText("Orbit lesson 15"))
        val before = visible("Orbit lesson 15").fetchSemanticsNode().boundsInRoot.top
        val videoRequests = browseCalls.toList()
        assertEquals(listOf(ChannelTab.VIDEOS, ChannelTab.VIDEOS), videoRequests)

        list.performTouchInput { swipeLeft() }
        visible("Mission control")
        visible("Launch replay")
        val top = visible("Live").fetchSemanticsNode().boundsInRoot.bottom
        val first = visible("Mission control").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Live list starts below the tab row", first - top < 32 * activity.resources.displayMetrics.density)
        visible("Live").assertIsSelected()
        assertEquals(videoRequests + ChannelTab.LIVE, browseCalls.toList())
        visible("Videos").performClick()
        val after = visible("Orbit lesson 15").fetchSemanticsNode().boundsInRoot.top
        assertEquals(before, after, 1f)
        assertEquals(videoRequests + ChannelTab.LIVE, browseCalls.toList())

        visible("Shorts").performClick()
        visible("Quick launch")
        assertEquals(videoRequests + listOf(ChannelTab.LIVE, ChannelTab.SHORTS), browseCalls.toList())
        playVideo("Quick launch")
        visible("Recommended")
        until { view?.player?.isPlaying == true }
        ui.runOnIdle { assertEquals("Quick launch", view!!.player!!.mediaMetadata.title.toString()) }
        ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        visible("Shorts").assertIsSelected()
        visible("Quick launch")
        assertEquals(videoRequests + listOf(ChannelTab.LIVE, ChannelTab.SHORTS), browseCalls.toList())
    }

    @Test fun streamsOnlyChannelStartsOnLive() {
        browseCalls.clear()
        ui.waitUntil(10_000) { ui.onNodeWithContentDescription("Search YouTube").isDisplayed() }
        ui.onNodeWithContentDescription("Search YouTube").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("radio")
        ui.onNode(hasSetTextAction()).performImeAction()
        visible("Radio Lab").performClick()
        visible("Radio broadcast")
        assertEquals(listOf(ChannelTab.LIVE), browseCalls.toList())
        visible("Live").assertIsSelected()
        ui.onNodeWithText("Videos").assertDoesNotExist()
        ui.onNodeWithText("Shorts").assertDoesNotExist()
    }

    // Hidden playback keeps only audio, like NewPipe and Grayjay. Video resumes on return.
    @Test fun hiddenActivityStopsVideoButKeepsAudio() {
        search()
        playVideo("Orbit lesson 1")
        visible("Recommended")
        until { view?.player?.isPlaying == true }
        val player = ui.runOnIdle { view!!.player!! }
        fun videoDisabled() = ui.runOnIdle { C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes }
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertTrue(videoDisabled())
        val hidden = ui.runOnIdle { player.currentPosition }
        Thread.sleep(1500)
        ui.runOnIdle { assertTrue(player.isPlaying && player.currentPosition > hidden) }
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertFalse(videoDisabled())
        until { player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO) && player.isPlaying }
    }
}
