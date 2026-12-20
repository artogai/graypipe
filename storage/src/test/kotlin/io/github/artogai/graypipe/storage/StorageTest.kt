package io.github.artogai.graypipe.storage

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class StorageTest {
    @TempDir lateinit var folder: File
    private fun open() = Room.databaseBuilder<SubscriptionDatabase>(File(folder, "feed.db").path)
        .setDriver(BundledSQLiteDriver()).build()
    private val a = Channel("a", "A")
    private val b = Channel("b", "B")
    private val now = 1000 * DAY
    private fun video(c: Channel, time: Long, key: String = c.id) = Publication(
        SearchVideo(VideoId(key), key, null, c.title, c, "2:03", false, null), time)

    @Test
    fun survivesRestartDeduplicatesAndCascades() = runBlocking {
        val db = open()
        val store = RoomSubscriptions(db)
        val first = try {
            assertEquals(2, store.follow(listOf(a, b, a)))
            assertEquals(0, store.follow(listOf(b)))
            val initial = store.channels.first().first()
            val sync = SubscriptionRefresh(store, { sub, _ ->
                val c = sub.channel
                ChannelUpdate(c, listOf(video(c, now - if (c == a) DAY else 0), video(c, now - 181 * DAY, "old")), true)
            }, { now })
            sync.refresh()
            initial
        } finally { db.close() }

        val reopened = open()
        try {
            val saved = RoomSubscriptions(reopened)
            assertEquals(listOf("b", "a"), saved.videos.first().map { it.video.title })
            assertTrue(saved.channels.first().all { it.checked == now })
            saved.unfollow("a")
            saved.follow(listOf(a))
            saved.save(first, ChannelUpdate(a, listOf(video(a, now)), true))
            assertEquals("b", saved.videos.first().single().video.title)
            saved.prune(now + DAY)
            assertTrue(saved.videos.first().isEmpty())
            assertEquals(2, saved.channels.first().size)
        } finally { reopened.close() }
    }

    @Test
    fun repeatedRefreshCoalescesAndResumesAfterInterruption() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            val channels = (1..200).map { Channel("id$it", "Name $it") }
            store.follow(channels)
            val entered = CompletableDeferred<Unit>()
            var calls = 0
            var time = now
            val sync = SubscriptionRefresh(store, { sub, _ ->
                time += 2000L
                if (++calls == 3) { entered.complete(Unit); awaitCancellation() }
                ChannelUpdate(sub.channel, emptyList(), false)
            }, { time }, parallelism = 1)
            val job = launch { sync.refresh() }
            withTimeout(10000) { entered.await() }
            repeat(10) { sync.refresh(manual = true) }
            assertEquals(3, calls)
            job.cancelAndJoin()
            sync.refresh()
            sync.refresh(manual = true)
            assertEquals(201, calls)
            time += 6 * MINUTE
            sync.refresh()
            assertEquals(201, calls)
        } finally { db.close() }
    }

    @Test
    fun slowChannelDoesNotBlockRemainingChecksOrDuplicateWork() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            store.follow((1..12).map { Channel("id$it", "Name $it") })
            val release = CompletableDeferred<Unit>()
            val calls = mutableSetOf<String>()
            var active = 0
            var peak = 0
            val sync = SubscriptionRefresh(store, { sub, _ ->
                check(calls.add(sub.channel.id))
                peak = maxOf(peak, ++active)
                val n = calls.size
                try {
                    if (n == 1) release.await() else yield()
                    if (n in 2..4) throw SearchFailure(SearchProblem.NETWORK)
                    ChannelUpdate(sub.channel, emptyList(), false)
                } finally { active-- }
            }, { now })
            val job = launch { sync.refresh() }
            try {
                withTimeout(5000) { sync.state.first { it?.done == 11 } }
                sync.refresh(true)
                assertEquals(12, calls.size)
                assertEquals(3, peak)
                assertEquals(3, sync.state.value?.errors)
            } finally { release.complete(Unit) }
            job.join()
            assertEquals(9, store.channels.first().count { it.checked == now })
            assertEquals(3, store.channels.first().count { it.next == now + 5 * MINUTE })
        } finally { db.close() }
    }

    @Test
    fun changingThumbnailSourceKeepsImageAndUpdatesMetadata() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(a))
            val sub = store.channels.first().single().copy(checked = now)
            val entry = video(a, now)
            for (url in listOf("browse", "rss")) {
                val item = entry.copy(video = entry.video.copy(image = url, title = url))
                store.save(sub, ChannelUpdate(a, listOf(item), true))
            }
            val saved = store.videos.first().single().video
            assertEquals("browse", saved.image)
            assertEquals("rss", saved.title)
        } finally { db.close() }
    }

    @Test
    fun activeChannelsAppearEarlyWithoutStarvingOverdueChecks() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            val stale = Channel("stale", "Stale")
            val fresh = Channel("fresh", "Fresh")
            store.follow(listOf(a, b, stale, fresh))
            for (sub in store.channels.first()) {
                val scheduled = when (sub.channel) {
                    a -> sub.copy(checked = now - DAY - MINUTE, next = now - MINUTE)
                    b -> sub.copy(checked = now - 15 * MINUTE, next = now)
                    stale -> sub.copy(checked = now - 2 * DAY, next = now - DAY)
                    else -> continue
                }
                store.save(scheduled, null)
            }
            val order = mutableListOf<String>()
            SubscriptionRefresh(store, { sub, _ ->
                order.add(sub.channel.id)
                ChannelUpdate(sub.channel, emptyList(), false)
            }, { now }, parallelism = 1).refresh()
            assertEquals(listOf("fresh", "stale", "b", "a"), order)
        } finally { db.close() }
    }
}
