package io.github.artogai.graypipe.storage

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import kotlin.test.*

class RefreshFailureTest {
    @Test
    fun rateLimitStopsBatchAndPreservesPriorResults() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<SubscriptionDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val store = RoomSubscriptions(db)
            val a = Channel("a", "a")
            val b = Channel("b", "b")
            store.follow(listOf(a,b))
            var now = DAY * 1000
            var attempts = 0
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
                attempts++
                if (attempts >= 3) throw SearchFailure(SearchProblem.RATE_LIMIT)
                val c = sub.channel
                val video = SearchVideo(VideoId(c.id), c.title, null, c.title, c, null, false, null)
                ChannelUpdate(c, listOf(Publication(video, now)), false)
            }, { now }, parallelism = 1)
            sync.refresh()
            val initial = store.videos.first()
            now += 10 * MINUTE
            assertFailsWith<SearchFailure> { sync.refresh(true) }
            sync.refresh(true)
            assertEquals(3, attempts)
            assertEquals(initial, store.videos.first())
            assertEquals(0, store.channels.first().sumOf { it.failures })
            assertNull(sync.state.value)
        } finally { db.close() }
    }

    @Test
    fun rateLimitDrainsConcurrentRequestsAndStopsQueue() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<SubscriptionDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val store = RoomSubscriptions(db)
            store.follow((1..20).map { Channel("id$it", "Channel $it") })
            var started = 0
            val limited = CompletableDeferred<Unit>()
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
                if (++started == 3) {
                    limited.complete(Unit)
                    throw SearchFailure(SearchProblem.RATE_LIMIT)
                }
                limited.await()
                val c = sub.channel
                val video = SearchVideo(VideoId(c.id), c.title, null, c.title, c, null, false, null)
                ChannelUpdate(c, listOf(Publication(video, DAY * 1000)), false)
            }, { DAY * 1000 })
            withTimeout(5000) { assertFailsWith<SearchFailure> { sync.refresh() } }
            sync.refresh(true)
            assertEquals(3, started)
            assertEquals(2, store.videos.first().size)
            assertEquals(2, store.channels.first().count { it.checked != 0L })
            assertNull(sync.state.value)
        } finally { db.close() }
    }

    @Test
    fun unexpectedChannelErrorBacksOffWithoutAbortingThePass() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<SubscriptionDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(Channel("bad", "Bad"), Channel("good", "Good")))
            val time = DAY * 1000
            val calls = mutableListOf<String>()
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
                calls += sub.channel.id
                require(sub.channel.id != "bad") { "Malformed channel" }
                ChannelUpdate(sub.channel, emptyList(), false)
            }, { time }, parallelism = 1)
            sync.refresh()
            assertEquals(listOf("bad", "good"), calls)
            val saved = store.channels.first().associateBy { it.channel.id }
            assertEquals(1, saved.getValue("bad").failures)
            assertTrue(saved.getValue("bad").next > time)
            assertEquals(time, saved.getValue("good").checked)
            sync.refresh(true)
            assertEquals(listOf("bad", "good"), calls)
            assertNull(sync.state.value)
        } finally { db.close() }
    }

    @Test
    fun partialSuccessStopsQueueUntilExactServerDeadline() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<SubscriptionDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(Channel("a", "a"), Channel("b", "b")))
            var time = DAY * 1000
            var requests = 0
            val source = object : ChannelSource {
                var until = 0L
                override fun rateLimitUntil() = until
                override suspend fun load(subscription: Subscription, seed: List<SearchVideo>,
                    confirmed: Set<VideoId>): ChannelUpdate {
                    if (++requests == 1) until = time + 15000
                    return ChannelUpdate(subscription.channel, emptyList(), false)
                }
            }
            val sync = SubscriptionRefresh(store, source, { time }, parallelism = 1)
            assertFailsWith<SearchFailure> { sync.refresh() }
            time += 14999
            sync.refresh(true)
            assertEquals(1, requests)
            time++
            sync.refresh()
            assertEquals(2, requests)
        } finally { db.close() }
    }

    // A tab failed: keep what is confirmed, but ask again soon instead of after the channel's usual interval.
    @Test
    fun partialUpdateIsSavedAndRetriedSoon() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<SubscriptionDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf(Channel("a", "a")))
            var time = DAY * 1000
            val seen = mutableListOf<Set<VideoId>>()
            val sync = SubscriptionRefresh(store, { sub, _, confirmed ->
                seen += confirmed
                val c = sub.channel
                fun row(id: String, duration: String?) = Publication(
                    SearchVideo(VideoId(id), id, null, c.title, c, duration, false, null), time - 100 * DAY)
                ChannelUpdate(c, listOf(row("timed", "2:03"), row("untimed", null)), false, partial = seen.size == 1)
            }, { time })
            sync.refresh()
            assertEquals(2, store.videos.first().size)
            assertEquals(1, store.channels.first().single().failures)
            time += 5 * MINUTE
            sync.refresh()
            // Only a video with a duration counts as confirmed.
            assertEquals(listOf(emptySet(), setOf(VideoId("timed"))), seen)
            assertEquals(0, store.channels.first().single().failures)
        } finally { db.close() }
    }

    // One line per pass shows silent fallbacks, such as every Atom feed being rejected.
    @Test
    fun passSummaryCountsFeedSourcesAndFailures() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<SubscriptionDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val store = RoomSubscriptions(db)
            store.follow(listOf("atom", "rejected", "missing", "down").map { Channel(it, it) })
            val lines = mutableListOf<String>()
            val sync = SubscriptionRefresh(store, { sub, _, _ ->
                val c = sub.channel
                when (c.id) {
                    "atom" -> ChannelUpdate(c, emptyList(), false, partial = true, live = true)
                    "rejected" -> ChannelUpdate(c, emptyList(), true, AtomStatus.REJECTED)
                    "missing" -> ChannelUpdate(c, emptyList(), true, AtomStatus.MISSING)
                    else -> throw SearchFailure(SearchProblem.NETWORK)
                }
            }, { DAY * 1000 }, parallelism = 1, log = { lines += it })
            sync.refresh()
            val summary = lines.single()
            for (part in listOf("channels=4", "ok=3", "NETWORK=1", "atom=1", "rejected=1", "missing=1", "page=2", "live=1", "partial=1")) {
                assertTrue(part in summary, summary)
            }
        } finally { db.close() }
    }
}
