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
            val sync = SubscriptionRefresh(store, { sub, _ ->
                attempts++
                if (attempts >= 3) throw SearchFailure(SearchProblem.RATE_LIMIT)
                val c = sub.channel
                val video = SearchVideo(VideoId(c.id), c.title, null, c.title, c, null, false, null)
                ChannelUpdate(c, listOf(Publication(video, now)), false)
            }, { now }, parallelism = 1)
            sync.refresh()
            val initial = store.videos.first()
            now += 6 * MINUTE
            assertFailsWith<SearchFailure> { sync.refresh(true) }
            sync.refresh(true)
            assertEquals(3, attempts)
            assertEquals(initial, store.videos.first())
            assertEquals(1, store.channels.first().sumOf { it.failures })
            assertNull(sync.state.value)
        } finally { db.close() }
    }

    @Test
    fun rateLimitCancelsConcurrentRequestsAndStopsQueue() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<SubscriptionDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val store = RoomSubscriptions(db)
            store.follow((1..20).map { Channel("id$it", "Channel $it") })
            var started = 0
            var cancelled = 0
            val sync = SubscriptionRefresh(store, { _, _ ->
                if (++started == 3) throw SearchFailure(SearchProblem.RATE_LIMIT)
                try { awaitCancellation() } finally { cancelled++ }
            }, { DAY * 1000 })
            withTimeout(5000) { assertFailsWith<SearchFailure> { sync.refresh() } }
            sync.refresh(true)
            assertEquals(3, started)
            assertEquals(2, cancelled)
            assertNull(sync.state.value)
        } finally { db.close() }
    }
}
