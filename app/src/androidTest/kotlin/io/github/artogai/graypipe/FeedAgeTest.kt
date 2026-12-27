package io.github.artogai.graypipe

import android.text.format.DateUtils
import io.github.artogai.graypipe.core.*
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedAgeTest {
    private val now = ZonedDateTime.of(2026, 12, 28, 15, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val ages = listOf(0, 1, 5, 59, 60, 61, 23 * 60, 24 * 60, 38 * 60, 3 * 1440, 7 * 1440 - 1, 7 * 1440, 200 * 1440, 400 * 1440)

    @Test fun agesReadAsAndroidWritesThem() {
        val text = AgeText(now, Locale.getDefault())
        for (minutes in ages) {
            val time = now - minutes * MINUTE
            assertEquals("$minutes", DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString(), text.of(time))
        }
    }

    @Test fun rowsAreInOneLanguage() {
        val video = SearchVideo(VideoId("orbit000001"), "", null, null, null, null, false, "385123 views")
        fun row(minutes: Int, russian: Boolean) =
            feedRows(listOf(Publication(video, now - minutes * MINUTE)), now, russian).single().detail
        assertEquals("385 тыс. просмотров · 2 часа назад", row(120, true))
        assertEquals("385 тыс. просмотров · 3 дня назад", row(3 * 1440, true))
        assertEquals("385K views · 2 hours ago", row(120, false))
    }

    // YouTube names the authors before the views of a video of several channels.
    @Test fun jointVideosKeepTheirViews() {
        fun row(detail: String, russian: Boolean) = feedRows(listOf(Publication(
            SearchVideo(VideoId("orbit000001"), "", null, null, null, null, false, detail), now - 120 * MINUTE)), now, russian).single().detail
        assertEquals("98 тыс. просмотров · 2 часа назад", row("Orbit и Comet · 98 тыс. просмотров · 2 часа назад", true))
        assertEquals("98K views · 2 hours ago", row("Orbit views and Comet · 98K views · 2 hours ago", false))
    }

    // Hidden rows keep the end of the list in view, so nothing else would stop the requests.
    @Test fun listOfLockedVideosWaitsForATap() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
        var pages = 0
        val api = object : SearchProvider {
            override suspend fun suggestions(query: String) = emptyList<String>()
            override suspend fun page(feed: Feed, continuation: String?) = SearchPage(listOf(SearchVideo(
                VideoId("members${(1000 + pages++)}"), "", null, null, null, null, false, null, members = true)), "$pages")
        }
        val list = ResultList(Feed.Contents(Playlist("PLorbit000001", "", null, null, null)))
        runBlocking {
            repeat(4) { list.request(api).join() }
            assertFalse(list.manual)
            list.request(api).join()
            assertTrue(list.manual)
            list.more()
            list.request(api).join()
            assertFalse(list.manual)
        }
    }
}
