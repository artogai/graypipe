package io.github.artogai.graypipe

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentUris
import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import io.github.artogai.graypipe.core.OfflineCatalog
import org.junit.*
import org.junit.Assert.*

@UnstableApi
class DownloadUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun openVideo() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        files().forEach { app.contentResolver.delete(it.second, null, null) }
        ui.waitUntil(12_000) { ui.runOnUiThread<Boolean> { ui.activity.playback != null } }
        val row = OfflineCatalog("").videos.first()
        ui.runOnUiThread { ui.activity.playback!!.playback.select(row.id, "search", row) }
        ui.waitUntil(12_000) { ui.runOnUiThread<Boolean> { ui.activity.findViewById<android.view.View>(R.id.more) != null } }
    }

    @After fun close() {
        ui.runOnIdle { ui.activity.closeVideo() }
        files().forEach { app.contentResolver.delete(it.second, null, null) }
    }

    /** The finished downloads of this app. */
    private fun files(): List<Pair<String, Uri>> {
        val table = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns._ID)
        return app.contentResolver.query(table, columns, null, null, null)!!.use { rows ->
            generateSequence { rows.takeIf { it.moveToNext() } }
                .map { it.getString(0) + it.getString(1) to ContentUris.withAppendedId(table, it.getLong(2)) }.toList()
        }
    }

    private fun openDialog() {
        ui.runOnUiThread { ui.activity.findViewById<android.view.View>(R.id.more).performClick() }
        // The menu cannot be tapped while it opens.
        ui.waitUntil(5_000) { runCatching { onView(withText("Download")).perform(click()) }.isSuccess }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("360p").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun android.view.View.lists(): List<android.widget.ListView> = when (this) {
        is android.widget.ListView -> listOf(this)
        is android.view.ViewGroup -> (0 until childCount).flatMap { getChildAt(it).lists() }
        else -> emptyList()
    }

    private fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    // On a screen 360 dp wide, three rows were a few pixels higher than the space below the button.
    @Test fun shortMenuDoesNotScroll() {
        val before = shell("wm density").lines().last { "density" in it }.substringAfter(": ").trim()
        try {
            shell("wm density ${app.resources.displayMetrics.widthPixels * 160 / 360}")
            ui.waitUntil(8_000) {
                runCatching { ui.runOnUiThread<Boolean> {
                    ui.activity.resources.configuration.screenWidthDp == 360 && ui.activity.findViewById<android.view.View>(R.id.more) != null
                } }.getOrDefault(false)
            }
            checkShortMenu()
        } finally {
            shell("wm density $before")
        }
    }

    private fun checkShortMenu() {
        // Chapters arrive a moment after the video.
        ui.waitUntil(5_000) {
            ui.runOnUiThread { ui.activity.findViewById<android.view.View>(R.id.more).performClick() }
            ui.runOnUiThread<Boolean> { ui.activity.window.decorView.lists().singleOrNull()?.count == 3 }
        }
        ui.waitForIdle()
        ui.runOnIdle {
            val list = ui.activity.window.decorView.lists().single()
            assertEquals(list.count, list.childCount)
            assertFalse(list.canScrollVertically(1) || list.canScrollVertically(-1))
        }
    }

    private fun saved(name: String): MediaMetadataRetriever {
        ui.waitUntil(12_000) { files().any { it.first == name } }
        ui.waitUntil(12_000) { app.graph.downloads.state.value == null }
        assertFalse("Unfinished tracks do not stay", app.downloadParts.exists())
        return MediaMetadataRetriever().apply { setDataSource(app, files().single().second) }
    }

    private fun MediaMetadataRetriever.has(key: Int) = extractMetadata(key) == "yes"

    @Test fun videoIsSavedWithItsSound() {
        openDialog()
        ui.onNodeWithText("1080p").assertIsSelected()
        ui.onNodeWithText("720p").performClick().assertIsSelected()
        ui.onNode(hasText("Download") and hasClickAction()).performClick()
        saved("Download/GrayPipe/Orbit lesson 1.mp4").use {
            assertTrue(it.has(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            assertTrue(it.has(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            val length = it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            assertTrue("$length", length in 19_000..21_000)
        }
    }

    @Test fun soundIsSavedAlone() {
        openDialog()
        ui.onNodeWithText("360p").performTouchInput { swipeLeft() }
        ui.onNodeWithText("Audio").assertIsSelected()
        ui.onNodeWithText("Opus 137 kbps").performClick()
        // Each tab keeps its choice.
        ui.onNodeWithText("Video").performClick()
        ui.onNodeWithText("1080p").assertIsSelected()
        ui.onNodeWithText("Audio").performClick()
        ui.onNodeWithText("Opus 137 kbps").assertIsSelected()
        ui.onNodeWithText("M4A 128 kbps").performClick().assertIsSelected()
        ui.onNode(hasText("Download") and hasClickAction()).performClick()
        saved("Download/GrayPipe/Orbit lesson 1.m4a").use {
            assertFalse(it.has(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            assertTrue(it.has(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
        }
    }

    // The popup is still on the screen for a moment after the first tap.
    @Test fun doubleTapDownloadsOnce() {
        openDialog()
        val button = ui.onNode(hasText("Download") and hasClickAction()).fetchSemanticsNode()
        val at = button.positionOnScreen + Offset(button.size.width / 2f, button.size.height / 2f)
        repeat(2) {
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, time + action * 20, action, at.x, at.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true)
            }
            SystemClock.sleep(60)
        }
        ui.waitUntil(12_000) { files().isNotEmpty() && app.graph.downloads.state.value == null }
        assertEquals(1, files().size)
    }

    // The notification is updated rarely, because an update during a tap loses the tap.
    @Test fun cancelShowsTheNextDownloadAtOnce() {
        val manager = app.getSystemService(NotificationManager::class.java)
        fun shown() = manager.activeNotifications.firstOrNull { it.tag == null && it.notification.group == "progress" }?.notification
        fun title() = shown()?.extras?.getString(Notification.EXTRA_TITLE)
        fun wait(time: Long, condition: () -> Boolean) {
            val limit = SystemClock.uptimeMillis() + time
            while (!condition()) {
                assertTrue("Shows ${title()}", SystemClock.uptimeMillis() < limit)
                SystemClock.sleep(20)
            }
        }
        val video = OfflineCatalog("").videos.first()
        LocalPlayback.download = kotlinx.coroutines.CompletableDeferred()
        try {
            val option = kotlinx.coroutines.runBlocking { LocalPlayback.downloads(video.id) }!!.videos.first()
            ui.runOnUiThread { listOf("First", "Second").forEach { app.graph.downloads.add(video.id, it, option) } }
            wait(5_000) { title() == "First" }
            val cancel = shown()!!.actions.single().actionIntent
            cancel.send()
            wait(1_500) { title() == "Second" }
            // A second tap that was meant for the first download.
            cancel.send()
            SystemClock.sleep(300)
            assertEquals("Second", app.graph.downloads.state.value?.title)
            shown()!!.actions.single().actionIntent.send()
            wait(1_500) { app.graph.downloads.state.value == null && shown() == null }
        } finally {
            LocalPlayback.download?.complete(Unit)
            LocalPlayback.download = null
        }
    }

    @Test fun eachNotificationOpensItsOwnFileAfterARestart() {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        fun saved() = manager.activeNotifications.filter { it.notification.extras.getString(Notification.EXTRA_TEXT) == "Saved to Download/GrayPipe" }
        val video = OfflineCatalog("").videos.first()
        // A new object numbers its notifications like a new process.
        repeat(2) { count ->
            ui.runOnUiThread {
                val downloads = Downloads(app.applicationContext as android.app.Application, LocalPlayback, io.github.artogai.graypipe.core.NetworkMonitor.AlwaysOnline)
                kotlinx.coroutines.runBlocking { LocalPlayback.downloads(video.id) }!!.let { downloads.add(video.id, it.title, it.videos.first()) }
            }
            ui.waitUntil(12_000) { files().size == count + 1 }
            ui.waitForIdle()
            SystemClock.sleep(500)
        }
        assertEquals(2, saved().size)
        assertEquals(2, saved().map { it.notification.contentIntent }.distinct().size)
        manager.cancelAll()
    }

    // The reader takes an error for the end of the track.
    @Test fun halfATrackIsNotSaved() {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        LocalPlayback.cut = 10_000
        try {
            openDialog()
            ui.onNode(hasText("Download") and hasClickAction()).performClick()
            ui.waitUntil(12_000) {
                manager.activeNotifications.any { it.tag == "ended" }
            }
            assertEquals(app.getString(R.string.download_failed),
                manager.activeNotifications.single { it.tag == "ended" }.notification.extras.getString(Notification.EXTRA_TEXT))
            assertEquals(emptyList<Any>(), files())
        } finally {
            LocalPlayback.cut = null
            manager.cancelAll()
        }
    }

    // Android ended the process while a file was joined.
    @Test fun halfJoinedFilesAreClearedAtTheStart() {
        fun insert(name: String, pending: Int) = app.contentResolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/GrayPipe")
                put(MediaStore.MediaColumns.IS_PENDING, pending)
            })!!.also { uri -> app.contentResolver.openOutputStream(uri)!!.use { it.write(1) } }
        val now = System.currentTimeMillis() / 1000
        val half = insert("half.mp4", 1)
        val done = insert("done.mp4", 0)
        app.clearHalfJoined(before = now - 60)
        app.contentResolver.openInputStream(half)!!.close()
        app.clearHalfJoined(before = now + 60)
        assertEquals("Already gone", 0, app.contentResolver.delete(half, null, null))
        assertEquals("A finished file stays", 1, app.contentResolver.delete(done, null, null))
    }

    @Test fun qualityFollowsTheSetting() {
        ui.runOnIdle { app.graph.settings.update { copy(autoHeight = 720) } }
        try {
            openDialog()
            ui.onNodeWithText("720p").assertIsSelected()
            ui.onNodeWithText("Cancel").performClick()
            ui.onNodeWithText("360p").assertDoesNotExist()
        } finally {
            ui.runOnIdle { app.graph.settings.update { Settings() } }
        }
    }
}
