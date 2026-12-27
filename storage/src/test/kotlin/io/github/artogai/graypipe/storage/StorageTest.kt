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
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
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
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
                time += 2000L
                if (++calls == 3) { entered.complete(Unit); awaitCancellation() }
                ChannelUpdate(sub.channel, emptyList(), false)
            }, { time }, parallelism = 1, waitBetweenBatches = {})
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
            val crowded = CompletableDeferred<Unit>()
            val calls = mutableSetOf<String>()
            var active = 0
            var peak = 0
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
                check(calls.add(sub.channel.id))
                peak = maxOf(peak, ++active)
                if (active == 3) crowded.complete(Unit)
                val n = calls.size
                try {
                    // Hold the second check until the third runs, so the peak does not depend on timing.
                    if (n == 1) release.await() else crowded.await()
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
    fun atomKeepsTheThumbnailAndTitleOfTheTab() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(a))
            val sub = store.channels.first().single().copy(checked = now)
            val entry = video(a, now)
            suspend fun save(name: String, fromTab: Boolean): SearchVideo {
                val item = entry.copy(video = entry.video.copy(image = name, title = name, detail = name), fromTab = fromTab)
                store.save(sub, ChannelUpdate(a, listOf(item), true))
                return store.videos.first().single().video
            }
            save("browse", fromTab = true)
            // Atom has the original title, the channel page may show a translation. The feed follows the page.
            val saved = save("rss", fromTab = false)
            assertEquals(listOf("browse", "browse", "rss"), listOf(saved.image, saved.title, saved.detail))
            assertEquals("renamed", save("renamed", fromTab = true).title)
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
            SubscriptionRefresh(store, { sub, _, _ ->
                order.add(sub.channel.id)
                ChannelUpdate(sub.channel, emptyList(), false)
            }, { now }, parallelism = 1).refresh()
            assertEquals(listOf("fresh", "stale", "b", "a"), order)
        } finally { db.close() }
    }

    @Test
    fun automaticCapManualIntervalsAndFullImport() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            val channels = (1..200).map { Channel("id$it", "Name $it") }
            store.follow(channels)
            val calls = mutableListOf<String>()
            val pauses = mutableListOf<Long>()
            var time = now
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
                calls.add(sub.channel.id)
                ChannelUpdate(sub.channel, emptyList(), false)
            }, { time }, waitBetweenBatches = { pauses.add(it) })
            sync.refresh()
            assertEquals(100, calls.size)
            assertEquals(1, pauses.size)
            sync.refresh()
            assertEquals(200, calls.distinct().size)
            assertEquals(2, pauses.size)
            val intervals = listOf(15L, 30L, 60L, 240L, 720L, 1440L)
            store.channels.first().forEachIndexed { index, sub ->
                store.save(sub.copy(next = now + intervals[index % 6] * MINUTE), null)
            }
            calls.clear()
            time += 5 * MINUTE
            sync.refresh(true)
            assertEquals(34, calls.size)
            sync.refresh(true)
            assertEquals(34, calls.size)
            time += DAY
            val imported = (1..200).map { Channel("new$it", "New $it") }
            store.follow(imported)
            calls.clear()
            pauses.clear()
            sync.refresh(seeds = imported.associate { it.id to emptyList() })
            assertEquals(imported.map { it.id }.toSet(), calls.toSet())
            assertEquals(3, pauses.size)
            assertTrue(pauses.all { it in 6000L..12000L })
            calls.clear()
            pauses.clear()
            sync.refresh(true)
            assertEquals(200, calls.distinct().size)
            assertEquals(3, pauses.size)
        } finally { db.close() }
    }

    @Test
    fun swipeThresholdsNeverOverrideFailureBackoff() {
        for ((automatic, manual) in listOf(15 to 5, 30 to 10, 60 to 15, 240 to 30, 720 to 60, 1440 to 60)) {
            val sub = Subscription(a, 1, checked = now, next = now + automatic * MINUTE)
            val at = now + manual * MINUTE
            assertFalse(sub.due(at - 1, true))
            assertTrue(sub.due(at, true))
            assertFalse(sub.due(at, false))
            assertFalse(sub.copy(failures = 1).due(at, true))
            assertTrue(sub.due(sub.next, false))
        }
    }

    @Test
    fun videoListedByTwoChannelsKeepsEachCopy() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(a, b))
            val subs = store.channels.first().associateBy { it.channel.id }.mapValues { it.value.copy(checked = now) }
            val shared = video(a, now - DAY, "collab")
            store.save(subs.getValue("a"), ChannelUpdate(a, listOf(shared), false))
            val listed = Publication(shared.video.copy(author = b.title, channel = b), now - 2 * DAY, exact = false)
            store.save(subs.getValue("b"), ChannelUpdate(b, listOf(listed), true))
            val feed = store.videos.first().single()
            assertEquals(now - DAY, feed.published)
            assertTrue(feed.exact)
            assertEquals("a", feed.video.channel?.id)
            store.unfollow("b")
            assertEquals(now - DAY, store.videos.first().single().published)
            store.follow(listOf(b))
            val again = store.channels.first().single { it.channel.id == "b" }.copy(checked = now)
            store.save(again, ChannelUpdate(b, listOf(listed), true))
            store.unfollow("a")
            assertEquals("b", store.videos.first().single().video.channel?.id)
        } finally { db.close() }
    }

    // A scheduled stream saved before upcoming entries were filtered stays until the feed withdraws it.
    @Test
    fun withdrawnVideosLeaveTheFeed() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(a))
            val sub = store.channels.first().single()
            store.save(sub.copy(checked = now), ChannelUpdate(a, listOf(video(a, now, "kept"), video(a, now - 1, "soon")), false))
            val soon = store.videos.first().single { it.video.title == "soon" }.video.id
            store.save(sub.copy(checked = now), ChannelUpdate(a, emptyList(), false, withdrawn = listOf(soon)))
            assertEquals(listOf("kept"), store.videos.first().map { it.video.title })
        } finally { db.close() }
    }

    // Earlier versions saved scheduled streams from Atom: no views and no duration. Current code
    // never writes that combination, so pruning removes the leftovers.
    @Test
    fun pruningRemovesUnconfirmedScheduledStreams() = runBlocking {
        val db = open()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(a))
            val sub = store.channels.first().single()
            val scheduled = Publication(SearchVideo(VideoId("soon"), "soon", null, a.title, a, null, false, "0 views"), now)
            val fresh = Publication(SearchVideo(VideoId("new"), "new", null, a.title, a, "2:03", false, "0 views"), now)
            store.save(sub.copy(checked = now), ChannelUpdate(a, listOf(scheduled, fresh, video(a, now, "kept")), false))
            store.prune(now - DAY)
            assertEquals(listOf("kept", "new"), store.videos.first().map { it.video.title }.sorted())
        } finally { db.close() }
    }
}
