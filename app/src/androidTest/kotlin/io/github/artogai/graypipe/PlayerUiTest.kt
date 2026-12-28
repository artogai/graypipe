package io.github.artogai.graypipe

import androidx.compose.runtime.snapshots.Snapshot
import androidx.activity.compose.setContent
import android.view.MotionEvent
import android.os.SystemClock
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
import android.app.UiAutomation
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import androidx.media3.ui.R as MediaR
import io.github.artogai.graypipe.core.HIDDEN_VIDEO
import io.github.artogai.graypipe.core.MEMBERS_VIDEO
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.ChannelTab
import io.github.artogai.graypipe.core.Channel
import io.github.artogai.graypipe.core.FLIGHT_NOTES
import io.github.artogai.graypipe.core.Feed
import io.github.artogai.graypipe.core.OfflineCatalog
import io.github.artogai.graypipe.core.SearchPage
import io.github.artogai.graypipe.core.SearchProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height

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
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        LocalPlayback.extraction?.complete(Unit)
        LocalPlayback.extraction = null
        ui.runOnIdle {
            activity.closeVideo()
            activity.graph.settings.update { Settings() }
        }
    }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val mini get() = ui.onNodeWithContentDescription("Close video")
    private fun back() = ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }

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

    // Most tests start at a video or a channel. Typing a search first would cost each of them over a second.
    private fun openVideo() {
        until { activity.playback != null }
        val row = OfflineCatalog("").videos.first()
        ui.runOnUiThread { activity.playback!!.playback.select(row.id, "search", row) }
    }

    /** Opens a video that no list shows. */
    private fun openVideo(id: VideoId) {
        until { activity.playback != null }
        ui.runOnUiThread { activity.playback!!.playback.select(id, "link") }
    }

    private fun browser() = androidx.lifecycle.ViewModelProvider(activity)[BrowserModel::class.java].browser

    private fun openChannel() {
        visible("Subscriptions")
        ui.runOnUiThread { browser().visit(OfflineCatalog("").channel) }
        visible("Playlists")
    }

    private fun open(): Player {
        openVideo()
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

    // Android can stop the job while the app is open. The refresh goes on and needs a new one when the app is hidden.
    @Test fun hiddenRefreshGetsANewJob() = refreshHidden(before = {
        shell("cmd jobscheduler stop ${activity.packageName}")
        until { activity.getSystemService(android.app.job.JobScheduler::class.java).getPendingJob(FeedJob.ID) == null }
        assertNotNull(activity.graph.subscriptions.progress.value)
    }) { it.complete(Unit) }

    /** Starts a refresh that waits for [end], hides the app and expects that the job ends too. */
    private fun refreshHidden(before: () -> Unit = {}, end: (kotlinx.coroutines.CompletableDeferred<Unit>) -> Unit) {
        val feed = kotlinx.coroutines.CompletableDeferred<Unit>()
        LocalPlayback.feed = feed
        val jobs = activity.getSystemService(android.app.job.JobScheduler::class.java)
        val model = activity.graph.subscriptions
        val channel = OfflineCatalog("").channel
        fun wait(what: String, condition: () -> Boolean) {
            val limit = SystemClock.uptimeMillis() + 8_000
            while (!condition()) {
                assertTrue(what, SystemClock.uptimeMillis() < limit)
                SystemClock.sleep(50)
            }
        }
        fun runs() = "io.github.artogai.graypipe.FeedJob" in shell("dumpsys activity services ${activity.packageName}")
        until { activity.playback != null }
        try {
            ui.runOnUiThread { model.follow(listOf(channel)) }
            wait("The job starts with the refresh") { runs() }
            before()
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            SystemClock.sleep(300)
            wait("The hidden refresh has a job") { runs() }
            assertNotNull("Hiding the app changes nothing", model.progress.value)
            end(feed)
            wait("The refresh ends") { model.progress.value == null }
            wait("The job ends") { !runs() && jobs.getPendingJob(FeedJob.ID) == null }
        } finally {
            feed.complete(Unit)
            LocalPlayback.feed = null
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            ui.runOnUiThread { model.unfollow(channel.id) }
        }
    }

    private fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    @Test fun refreshFinishesWithTheAppHidden() = refreshHidden { it.complete(Unit) }

    @Test fun androidCanStopAHiddenRefresh() = refreshHidden { shell("cmd jobscheduler stop ${activity.packageName}") }

    @Test fun firstVideoIsPreparedOnlyWhileNoVideoIsOpen() {
        visible("Subscriptions")
        val before = LocalPlayback.prewarms.get()
        ui.activityRule.scenario.recreate()
        until { LocalPlayback.prewarms.get() == before + 1 }
        open()
        ui.activityRule.scenario.recreate()
        visible("Recommended")
        assertEquals(before + 1, LocalPlayback.prewarms.get())
    }

    @Test fun keyboardLeavesTheChannelFilterVisible() {
        // A long list opens the sheet half way, where the keyboard used to cover the field.
        ui.runOnIdle {
            activity.graph.subscriptions.follow((1..40).map { Channel("UC" + it.toString().padStart(22, '0'), "Channel $it") })
        }
        visible("Subscriptions").performClick()
        visible("Filter channels").performClick()
        fun keyboard() = androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())?.bottom ?: 0
        until { keyboard() > 0 }
        ui.waitForIdle()
        val field = ui.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInWindow
        val top = ui.runOnUiThread { activity.window.decorView.height - keyboard() }
        assertTrue("Field ends at ${field.bottom}, keyboard starts at $top", field.bottom <= top)
    }

    @Test fun rotationKeepsSeekBarVisibleAndTouchable() {
        val player = open()
        // The emulator may show black after a decoder that started without a surface gets one, also in a bare
        // Media3 player. The surface exists by now, so a new decoder starts on it.
        ui.runOnUiThread { player.stop(); player.prepare() }
        until { player.playbackState == Player.STATE_READY }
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

    // Swipe on the video, below the status bar. Release speed and direction decide, so a short flick
    // is enough and a long pull is not required.
    private fun dragVideo(distance: Float, millis: Long) = ui.onRoot().performTouchInput {
        val start = Offset(centerX, 120.dp.toPx())
        swipe(start, start.copy(y = start.y + distance.dp.toPx()), millis)
    }

    private fun settledExpanded() {
        ui.waitForIdle()
        assertEquals(0, ui.onAllNodesWithContentDescription("Close video").fetchSemanticsNodes().size)
    }

    @Test fun flickOrMediumDragMinimizesButANudgeDoesNot() {
        open()
        dragVideo(30f, 1_000)
        settledExpanded()
        dragVideo(30f, 80)
        ui.waitUntil(5_000) { mini.isDisplayed() }
        mini.performTouchInput { swipe(center, center.copy(y = centerY - height * 6)) }
        ui.waitUntil(5_000) { !mini.isDisplayed() }
        // An unhurried drag needs no speed once it is long enough.
        dragVideo(100f, 700)
        ui.waitUntil(5_000) { mini.isDisplayed() }
    }

    // Phone logs showed swipes lost when the finger first drifted sideways past the touch slop.
    @Test fun swipeThatStartsSlightlySidewaysStillMinimizes() {
        open()
        ui.onRoot().performTouchInput {
            val start = Offset(centerX, 120.dp.toPx())
            down(start)
            moveBy(Offset(10.dp.toPx(), 6.dp.toPx()), 16)
            repeat(6) { moveBy(Offset(2.dp.toPx(), 18.dp.toPx()), 16) }
            up()
        }
        ui.waitUntil(5_000) { mini.isDisplayed() }
    }

    @Test fun seekBarKeepsAFingerThatDriftsDown() {
        val player = open()
        val bar = Rect()
        ui.runOnUiThread {
            player.seekTo(1_000)
            view!!.showController()
            view!!.findViewById<View>(MediaR.id.exo_progress).getGlobalVisibleRect(bar)
        }
        val origin = ui.onRoot().fetchSemanticsNode().positionInWindow
        ui.onRoot().performTouchInput {
            down(Offset(bar.left + bar.width() * .2f, bar.exactCenterY()) - origin)
            repeat(4) { moveBy(Offset(3.dp.toPx(), 4.dp.toPx()), 16) }
            repeat(10) { moveBy(Offset(12.dp.toPx(), 0f), 16) }
            up()
        }
        until { player.currentPosition > 9_000 }
        settledExpanded()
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
        visible(FLIGHT_NOTES)
        val resume = kotlinx.coroutines.CompletableDeferred<Unit>()
        LocalPlayback.refresh = resume
        try {
            ui.runOnIdle {
                player.stop()
                LocalPlayback.forbidden.set(true)
                player.prepare()
            }
            // Recovery shows the ordinary loader over the opened row, and the page stays.
            until { view == null }
            visible(FLIGHT_NOTES)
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
        visible(FLIGHT_NOTES)
    }

    @Test fun linksInTheDescriptionSeekAndOpenPlaylists() {
        val player = open()
        ui.onNodeWithText("Orbit lesson 1").performClick()
        // The video of the page goes on when a link puts it into a playlist.
        visible(FLIGHT_NOTES).performFirstLinkClick { it.start > 50 }
        visible("24 / 24")
        ui.runOnIdle {
            assertSame(player, view!!.player)
            assertEquals(5_000L, player.currentPosition)
        }
        visible(FLIGHT_NOTES).performFirstLinkClick()
        until { player.currentPosition < 1_000 }
        visible(FLIGHT_NOTES).performFirstLinkClick { it.start > 30 }
        ui.waitUntil(5_000) { mini.isDisplayed() }
        visible("Orbit course")
        // The list opens at the video that plays, its last one.
        visible("Orbit lesson 2")
    }

    @Test fun failedVideoShowsTheReasonAndALinkToYouTube() {
        openVideo(MEMBERS_VIDEO)
        visible("This video is available to members")
        visible("Open in YouTube")
        openVideo(HIDDEN_VIDEO)
        visible("This video is unavailable. It may be removed, hidden or blocked in your country.")
        visible("Back").performClick()
        visible("Subscriptions")
    }

    @Test fun channelLinksOpenTheChannel() {
        open()
        ui.onNodeWithText("Orbit lesson 1").performClick()
        visible(FLIGHT_NOTES).performFirstLinkClick { it.start > 65 }
        ui.waitUntil(5_000) { mini.isDisplayed() }
        // The address has no name; the page of the channel brings it.
        visible("Radio Lab")
        visible("Radio broadcast")
        back()
        val launched = activity.intent
        // Shared from another app, with the ID in the address.
        ui.runOnUiThread {
            activity.startActivity(android.content.Intent(activity, MainActivity::class.java)
                .setAction(android.content.Intent.ACTION_SEND)
                .putExtra(android.content.Intent.EXTRA_TEXT, "https://www.youtube.com/channel/UC0000000000000000000001"))
        }
        visible("Radio broadcast")
        visible("Radio Lab")
        back()
        ui.onNodeWithContentDescription("Search YouTube").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("https://youtube.com/@radiolab")
        visible("Open channel").performClick()
        visible("Radio broadcast")
        ui.runOnUiThread { activity.intent = launched }
    }

    @Test fun commentsTabSwitchesTheListWithRepliesAndTimestamps() {
        val player = open()
        ui.runOnIdle { player.seekTo(15_000) }
        visible("Comments").performClick()
        val stamped = visible("Liftoff at 0:05 was perfect")
        // The title and channel stay; only the list below the tabs changes.
        visible("Orbit lesson 1")
        assertFalse(ui.onNodeWithText("Orbit lesson 2").isDisplayed())
        stamped.performFirstLinkClick()
        until { player.currentPosition in 4_000..7_000 }
        visible("2 replies").performClick()
        visible("First reply")
        visible("Second reply")
        back()
        visible("Clear skies")
        // Start inside the list, above the system buttons.
        repeat(3) { ui.onRoot().performTouchInput { swipeUp(height * .85f, height * .45f) }; ui.waitForIdle() }
        visible("Second page comment")
        visible("Recommended").performClick()
        playVideo("Orbit lesson 2")
        playing("Orbit lesson 2")
    }

    @Test fun swipeSwitchesBetweenRecommendedAndComments() {
        open()
        visible("Orbit lesson 2").performTouchInput { swipeLeft() }
        visible("2 replies").performClick()
        visible("First reply").performTouchInput { swipeRight() }
        visible("Orbit lesson 2")
        assertFalse(ui.onNodeWithText("First reply").isDisplayed())
        // An open thread waits on its tab, and the title above the tabs never moves.
        visible("Orbit lesson 1")
        ui.onNodeWithText("Orbit lesson 2").performTouchInput { swipeLeft() }
        visible("First reply")
        back()
        // Another video starts at the top of its comments.
        visible("Clear skies").performTouchInput { swipeUp(startY = centerY, endY = centerY - 1500) }
        ui.waitUntil(10_000) { !ui.onNodeWithText("2 replies").isDisplayed() }
        ui.onRoot().performTouchInput { swipeRight() }
        playVideo("Orbit lesson 3")
        playing("Orbit lesson 3")
        visible("Orbit lesson 2").performTouchInput { swipeLeft() }
        visible("2 replies")
    }

    @Test fun rotatingDuringATabSwitchDoesNotLeaveTheListBetweenTabs() {
        open()
        ui.mainClock.autoAdvance = false
        visible("Comments").performClick()
        ui.mainClock.advanceTimeBy(100)
        ui.runOnUiThread { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        repeat(100) { ui.mainClock.advanceTimeByFrame(); Thread.sleep(16) }
        ui.mainClock.autoAdvance = true
        rotate(true)
        rotate(false)
        visible("Recommended")
        val pager = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
        assertEquals("Scroll ${pager.value()} of ${pager.maxValue()}", 0f, pager.value() % pager.maxValue(), .01f)
    }

    @Test fun rotationKeepsTheEndOfTheComments() {
        open()
        visible("Comments").performClick()
        visible("Clear skies")
        repeat(6) { ui.onRoot().performTouchInput { swipeUp(height * .85f, height * .45f) }; ui.waitForIdle() }
        val before = visible("Second page comment").fetchSemanticsNode().boundsInRoot
        rotate(true)
        rotate(false)
        assertEquals(before, visible("Second page comment").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun channelTabsLoadOnDemandAndRememberScroll() {
        browseCalls.clear()
        openChannel()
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
        // Back minimizes. The mini-player shows the title too, above the channel page.
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        visible("Shorts").assertIsSelected()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Quick launch").fetchSemanticsNodes().size == 2 }
        assertEquals(videoRequests + listOf(ChannelTab.LIVE, ChannelTab.SHORTS), browseCalls.toList())
    }

    @Test fun playlistOpensFromAChannelAndKeepsItsPlace() {
        openChannel()
        visible("Playlists").performClick()
        visible("24 videos")
        visible("Orbit course").performClick()
        visible("Orbit Lab · 24 videos")
        visible("Orbit lesson 24")
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasText("Orbit lesson 19"))
        val before = visible("Orbit lesson 19").fetchSemanticsNode().boundsInRoot.top
        playVideo("Orbit lesson 19")
        playing("Orbit lesson 19")
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        visible("Orbit Lab · 24 videos")
        assertEquals(before, ui.onAllNodesWithText("Orbit lesson 19").fetchSemanticsNodes().minOf { it.boundsInRoot.top }, 1f)
        back()
        visible("Playlists").assertIsSelected()
        visible("Orbit course")
    }

    @Test fun playlistTellsHowManyVideosAreForMembers() {
        openChannel()
        visible("Playlists").performClick()
        visible("Members course").performClick()
        visible("Orbit Lab · 3 videos")
        visible("2 members-only videos hidden")
        ui.onNodeWithText("Bonus broadcast").assertDoesNotExist()
    }

    @Test fun playerFollowsThePlaylist() {
        openChannel()
        visible("Playlists").performClick()
        visible("Orbit course").performClick()
        visible("Orbit lesson 24")
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasText("Orbit lesson 14"))
        playVideo("Orbit lesson 14")
        playing("Orbit lesson 14")
        visible("11 / 24")
        ui.runOnUiThread { view!!.findViewById<View>(R.id.next_video).performClick() }
        visible("12 / 24")
        playing("Orbit lesson 13")
        ui.runOnUiThread { view!!.findViewById<View>(R.id.next_video).performClick() }
        playing("Orbit lesson 12")
        rotate(true)
        rotate(false)
        visible("13 / 24")
        // The mini-player keeps following the playlist after its page is closed.
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        back()
        visible("Playlists").assertIsSelected()
        visible("Orbit lesson 12").performClick()
        visible("13 / 24").performClick()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        visible("Orbit Lab · 24 videos")
    }

    @Test fun playlistGoesOnWithTheAppHidden() {
        openPlaylist("Orbit lesson 24")
        playVideo("Orbit lesson 24")
        playing("Orbit lesson 24")
        val playback = checkNotNull(activity.playback).playback
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.runOnUiThread { view!!.player!!.seekTo(19_500) }
        val end = android.os.SystemClock.uptimeMillis() + 12_000
        fun place() = ui.runOnUiThread<Int?> { playback.state.value.run { place?.number.takeIf { player.exo?.isPlaying == true } } }
        while (place() != 2 && android.os.SystemClock.uptimeMillis() < end) android.os.SystemClock.sleep(50)
        assertEquals(2, place())
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        visible("2 / 12+")
    }

    @Test fun linksOpenPlaylists() {
        val launched = activity.intent
        fun share(link: String) = ui.runOnUiThread {
            activity.startActivity(android.content.Intent(activity, MainActivity::class.java)
                .setAction(android.content.Intent.ACTION_SEND).putExtra(android.content.Intent.EXTRA_TEXT, link))
        }
        // Until the page is there, Android may open a second activity instead of passing the link on.
        visible("Subscriptions")
        // The video starts first and then finds its place in the playlist.
        share("https://www.youtube.com/watch?v=orbit000022&list=PLorbit000001")
        visible("3 / 12+")
        visible("Orbit course")
        // The same link again brings the player back from the corner.
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        share("https://www.youtube.com/watch?v=orbit000022&list=PLorbit000001")
        visible("3 / 12+")
        // A link that cannot open says so in front of the player.
        share("https://www.youtube.com/playlist?list=WL")
        visible("Enter a link to a YouTube video, a channel or a public playlist.")
        ui.waitUntil(5_000) { mini.isDisplayed() }
        // A playlist alone opens as a list, with the player out of the way.
        share("https://www.youtube.com/playlist?list=PLorbit000001")
        ui.waitUntil(5_000) { mini.isDisplayed() }
        visible("Orbit course")
        visible("Orbit lesson 24")
        // Back returns to the page the list was opened over.
        back()
        visible("Enter a link to a YouTube video, a channel or a public playlist.")
        back()
        visible("Subscriptions")
        // Pasting works the same.
        ui.onNodeWithContentDescription("Search YouTube").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("https://youtube.com/playlist?list=PLorbit000001")
        visible("Open playlist").performClick()
        visible("Orbit lesson 24")
        // The scenario recognizes its activity by the intent, which a shared link replaces.
        ui.runOnUiThread { activity.intent = launched }
    }

    @Test fun playlistShowsTheCurrentVideoAfterThePlayer() {
        openChannel()
        visible("Playlists").performClick()
        visible("Orbit course").performClick()
        playVideo("Orbit lesson 24")
        playing("Orbit lesson 24")
        repeat(9) { step ->
            ui.runOnUiThread { view!!.findViewById<View>(R.id.next_video).performClick() }
            visible("${step + 2} / ${if (step < 8) "12+" else "24"}")
        }
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        // The mini-player shows the title too. The row comes first on the screen, right below the header.
        val header = visible("Orbit Lab · 24 videos").fetchSemanticsNode().boundsInRoot.bottom
        ui.waitUntil(5_000) {
            val row = ui.onAllNodesWithText("Orbit lesson 15").fetchSemanticsNodes().minOfOrNull { it.boundsInRoot.top }
            row != null && row - header in 0f..80 * activity.resources.displayMetrics.density
        }
    }

    private fun openPlaylist(row: String) {
        openChannel()
        visible("Playlists").performClick()
        visible("Orbit course").performClick()
        visible("Orbit lesson 24")
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performScrollToNode(hasText(row))
    }

    @Test fun channelOpenedFromAPlaylistReturnsToIt() {
        openPlaylist("Orbit lesson 19")
        val before = visible("Orbit lesson 19").fetchSemanticsNode().boundsInRoot
        ui.onAllNodesWithText("Orbit Lab").onFirst().performClick()
        visible("Videos").assertIsSelected()
        back()
        visible("Orbit Lab · 24 videos")
        assertEquals(before, visible("Orbit lesson 19").fetchSemanticsNode().boundsInRoot)
        back()
        visible("Playlists").assertIsSelected()
        back()
        visible("Subscriptions")
    }

    @Test fun reopenedPlaylistShowsTheVideoThatPlays() {
        openPlaylist("Orbit lesson 14")
        playVideo("Orbit lesson 14")
        playing("Orbit lesson 14")
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        back()
        visible("Playlists").assertIsSelected()
        visible("Orbit course").performClick()
        visible("Orbit Lab · 24 videos")
        // The mini-player shows the title as well.
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Orbit lesson 14").fetchSemanticsNodes().size == 2 }
    }

    // A list that fits is at its end too, but the viewer sees its top.
    @Test fun shortListStaysAtItsTopWhenThePageGetsShorter() {
        val height = androidx.compose.runtime.mutableStateOf(320.dp)
        val list = androidx.compose.foundation.lazy.LazyListState()
        ui.runOnUiThread {
            activity.setContent {
                KeepEnd(list)
                androidx.compose.foundation.lazy.LazyColumn(Modifier.height(height.value), list) {
                    items(10) { androidx.compose.foundation.layout.Spacer(Modifier.height(30.dp)) }
                }
            }
        }
        ui.waitForIdle()
        ui.runOnUiThread { height.value = 260.dp }
        ui.waitForIdle()
        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
    }

    private fun openRadio() {
        ui.waitUntil(10_000) { ui.onNodeWithContentDescription("Search YouTube").isDisplayed() }
        ui.onNodeWithContentDescription("Search YouTube").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("radio")
        ui.onNode(hasSetTextAction()).performImeAction()
        visible("Radio Lab").performClick()
        visible("Radio broadcast")
    }

    // Defaults keep the earlier behavior. Scheduled streams appear only when enabled and explain why they cannot play.
    // The tabs of a slow channel can arrive while the viewer already swipes. The touch and the scroll then
    // run before the next recomposition: the pager knew three pages while its content had one tab.
    @Test fun channelTabsMayArriveDuringASwipe() {
        val state = ChannelState(Channel("UC0000000000000000000000", "Orbit Lab"))
        val slow = object : SearchProvider {
            override suspend fun suggestions(query: String) = emptyList<String>()
            override suspend fun page(feed: Feed, continuation: String?): SearchPage = kotlinx.coroutines.awaitCancellation()
        }
        ui.runOnUiThread { activity.setContent { ChannelPages(state, slow, {}) {} } }
        until { state.pager.layoutInfo.visiblePagesInfo.isNotEmpty() }
        ui.runOnUiThread {
            state.initial.page = SearchPage(emptyList(), null, channelTabs = ChannelTab.entries)
            Snapshot.sendApplyNotifications()
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
                activity.window.decorView.dispatchTouchEvent(MotionEvent.obtain(time, time, action, 200f, 600f, 0))
            }
            assertEquals(100f, state.pager.dispatchRawDelta(100f))
        }
        visible("Shorts")
    }

    @Test fun hiddenAnnouncementsDoNotStopPaging() {
        openRadio()
        // Six hidden announcements sit on the first page; the replays continue on the second.
        repeat(3) { ui.onRoot().performTouchInput { swipeUp() }; ui.waitForIdle() }
        visible("Radio replay 5")
        // The first replay of the second page.
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Radio replay 6").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun channelFromTheWatchPageReplacesSettings() {
        open()
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        ui.onNodeWithContentDescription("Settings").performClick()
        visible("Show upcoming streams")
        val close = ui.onNodeWithContentDescription("Close video")
        close.performTouchInput { swipe(center, center.copy(y = centerY - height * 6)) }
        visible("Recommended")
        ui.onAllNodesWithText("Orbit Lab").onFirst().performClick()
        visible("Subscribe")
        ui.onNodeWithText("Show upcoming streams").assertDoesNotExist()
    }

    @Test fun lockedVideosAppearOnlyWhenEnabled() {
        openRadio()
        ui.onNodeWithText("Next broadcast").assertDoesNotExist()
        ui.onNodeWithText("Bonus broadcast").assertDoesNotExist()
        back()
        back()
        ui.onNodeWithContentDescription("Settings").performClick()
        visible("1080p")
        visible("Original")
        ui.onNodeWithText("Show upcoming streams").performClick()
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Show members-only videos"))
        ui.onNodeWithText("Show members-only videos").performClick()
        back()
        openRadio()
        visible("Bonus broadcast")
        visible("Members only · 0:20")
        visible("Next broadcast")
        ui.onAllNodesWithText("Upcoming").onFirst().assertIsDisplayed()
        playVideo("Next broadcast")
        visible("This stream hasn’t started yet or is offline.")
    }

    @Test fun streamsOnlyChannelStartsOnLive() {
        browseCalls.clear()
        ui.waitUntil(10_000) { ui.onNodeWithContentDescription("Search YouTube").isDisplayed() }
        ui.onNodeWithContentDescription("Search YouTube").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("radio")
        ui.onNode(hasSetTextAction()).performImeAction()
        visible("Radio Lab").performClick()
        visible("Radio broadcast")
        // Only Live is asked for; its second page may load too.
        assertEquals(listOf(ChannelTab.LIVE), browseCalls.toList().distinct())
        visible("Live").assertIsSelected()
        ui.onNodeWithText("Videos").assertDoesNotExist()
        ui.onNodeWithText("Shorts").assertDoesNotExist()
        // The row still says live, but the broadcast has ended, so it has comments.
        playVideo("Radio broadcast")
        until { view?.player?.isPlaying == true }
        visible("Recommended")
        visible("Comments")
    }

    // Hidden playback keeps only audio, like NewPipe and Grayjay. Video resumes on return.
    @Test fun hiddenActivityStopsVideoButKeepsAudio() {
        openVideo()
        visible("Recommended")
        until { view?.player?.isPlaying == true }
        val player = ui.runOnIdle { view!!.player!! }
        // Not runOnIdle: it waits two seconds for a visible page each time.
        fun videoDisabled() = ui.runOnUiThread<Boolean> { C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes }
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertTrue(videoDisabled())
        val hidden = ui.runOnUiThread<Long> { player.currentPosition }
        Thread.sleep(500)
        ui.runOnUiThread { assertTrue(player.isPlaying && player.currentPosition > hidden) }
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertFalse(videoDisabled())
        until { player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO) && player.isPlaying }
    }

    // Back from fullscreen used to close the video when the phone itself was rotated.
    @Test fun backLeavesRotationFullscreenFirst() {
        val player = open()
        ui.runOnUiThread { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        until { activity.window.decorView.run { width > height } }
        back()
        until { activity.window.decorView.run { height > width } }
        visible("Recommended")
        ui.runOnIdle { assertSame(player, view!!.player) }
    }

    // The fullscreen button locks the orientation until the phone is turned to match it, as YouTube does.
    @Test fun leavingButtonFullscreenReleasesTheLockOnceThePhoneIsUpright() {
        open()
        ui.runOnUiThread { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        onView(withId(MediaR.id.exo_fullscreen)).perform(click())
        until { activity.window.decorView.run { width > height } }
        back()
        until { activity.window.decorView.run { height > width } }
        // The emulator reports an upright phone, so the portrait lock ends.
        until { activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        visible("Recommended")
    }

    // Turning the phone made a vertical video a narrow strip, so its fullscreen stays upright.
    @Test fun verticalVideoFillsTheUprightScreen() {
        openChannel()
        visible("Shorts").performClick()
        playVideo("Quick launch")
        visible("Recommended")
        until { view?.player?.run { isPlaying && videoSize.height > videoSize.width } == true }
        val player = ui.runOnIdle { view!!.player!! }
        fun upright() = activity.window.decorView.run { height > width }
        fun picture() = view!!.findViewById<View>(MediaR.id.exo_content_frame)
        fun leaves() = ui.runOnIdle<Boolean> { view!!.findViewById<View>(MediaR.id.exo_fullscreen).contentDescription ==
            activity.getString(MediaR.string.exo_controls_fullscreen_exit_description) }
        fun fullscreen() {
            ui.runOnIdle { view!!.showController() }
            assertFalse(leaves())
            onView(withId(MediaR.id.exo_fullscreen)).perform(click())
            until { picture().width > activity.window.decorView.width * .9f && picture().height > picture().width * 1.7f }
        }
        fullscreen()
        assertTrue(leaves())
        ui.onNodeWithText("Recommended").assertDoesNotExist()
        onView(withId(R.id.video_title)).check(matches(isDisplayed()))
        // The phone returns to where it was before it was turned.
        rotate(true)
        rotate(false)
        until { upright() && picture().width > activity.window.decorView.width * .9f }
        back()
        visible("Recommended")
        ui.runOnIdle { assertTrue(upright()); assertSame(player, view!!.player) }
        rotate(true)
        rotate(false)
        visible("Recommended")
        // The next video of a playlist may be horizontal. It belongs on the page.
        fullscreen()
        openVideo()
        visible("Recommended")
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
    }

    // Opening a video showed a black fullscreen until extraction finished.
    @Test fun openingShowsTheWatchPageWhileExtracting() {
        LocalPlayback.extraction = kotlinx.coroutines.CompletableDeferred()
        search()
        playVideo("Orbit lesson 1")
        visible("Recommended")
        // Like Recommended, the Comments tab does not wait for the details that fill it.
        visible("Comments")
        ui.onAllNodesWithText("Orbit Lab").onFirst().assertIsDisplayed()
        ui.runOnIdle { assertNull(view) }
        LocalPlayback.extraction?.complete(Unit)
        until { view?.player?.isPlaying == true }
    }

    // YouTube and NewPipe minimize on Back instead of closing.
    @Test fun notificationTapExpandsTheMiniPlayer() {
        val player = open()
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        PlaybackService.openPlayer(activity).send()
        ui.waitUntil(5_000) { !mini.isDisplayed() }
        visible("Recommended")
        ui.runOnIdle { assertSame(player, view!!.player) }
    }

    private fun playing(title: String) = until {
        view?.player?.isPlaying == true && view?.findViewById<android.widget.TextView>(R.id.video_title)?.text == title
    }

    // The pause button used to vanish while the next video loaded, and the title jumped.
    @Test fun nextInTheMiniPlayerKeepsItsButtonsInPlace() {
        val player = open()
        back()
        ui.waitUntil(5_000) { mini.isDisplayed() }
        ui.runOnIdle { player.play() }
        val pause = ui.onNodeWithContentDescription("Pause")
        ui.waitUntil(5_000) { pause.isDisplayed() }
        val before = pause.getUnclippedBoundsInRoot()
        LocalPlayback.extraction = kotlinx.coroutines.CompletableDeferred()
        ui.onNodeWithContentDescription("Next video").performClick()
        until { view == null }
        pause.assertIsDisplayed()
        assertEquals(before, pause.getUnclippedBoundsInRoot())
        LocalPlayback.extraction?.complete(Unit)
        playing("Orbit lesson 2")
        assertEquals(before, pause.getUnclippedBoundsInRoot())
        mini.performClick()
        until { view == null }
    }

    // The notification, the lock screen and headsets send the same session commands.
    @Test fun systemControlsMoveBetweenVideosWhileHidden() {
        open()
        val token = androidx.media3.session.SessionToken(activity,
            android.content.ComponentName(activity, PlaybackService::class.java))
        val future = ui.runOnUiThread<com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>> {
            androidx.media3.session.MediaController.Builder(activity, token).buildAsync()
        }
        val controls = future.get(10, java.util.concurrent.TimeUnit.SECONDS)
        val playback = checkNotNull(activity.playback).playback
        // A button that comes and goes with each video shifts the other notification buttons.
        var steady = true
        instrumentation.runOnMainSync {
            assertTrue(controls.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
            controls.addListener(object : Player.Listener {
                override fun onAvailableCommandsChanged(commands: Player.Commands) {
                    if (!commands.contains(Player.COMMAND_SEEK_TO_NEXT) || !commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS)) steady = false
                }
            })
        }
        try {
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            fun wait(what: String, condition: () -> Boolean) {
                val end = android.os.SystemClock.uptimeMillis() + 12_000
                var met = false
                while (!met && android.os.SystemClock.uptimeMillis() < end) {
                    instrumentation.runOnMainSync { met = condition() }
                    if (!met) android.os.SystemClock.sleep(50)
                }
                assertTrue(what, met)
            }
            fun plays(title: String) = wait("Playing $title") { controls.isPlaying && controls.mediaMetadata.title == title }
            fun next() {
                wait("Next is known") { playback.state.value.next != null }
                instrumentation.runOnMainSync { controls.seekToNext() }
            }
            next()
            plays("Orbit lesson 2")
            // The second video never rendered a frame, and still knows what comes next.
            next()
            plays("Orbit lesson 3")
            instrumentation.runOnMainSync { controls.seekToPrevious() }
            plays("Orbit lesson 2")
            assertTrue("Next and previous stay in place", steady)
        } finally {
            instrumentation.runOnMainSync { controls.release() }
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
    }
}
