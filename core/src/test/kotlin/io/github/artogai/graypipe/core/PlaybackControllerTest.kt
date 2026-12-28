package io.github.artogai.graypipe.core

import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerTest {
    private val video = VideoId("a1234567890")
    private val a = ProfileId("a")
    private val b = ProfileId("b")
    private val c = ProfileId("c")
    private val future = Instant.DISTANT_FUTURE

    private class FakePlayer(
        val source: Extraction.Source, val audio: AudioTrack?, val start: PlayerStart, val events: PlayerEvents,
    ) : PlayerHandle {
        override var positionMs = start.positionMs
        override var playWhenReady = start.playWhenReady
        override var muted = start.muted
        override var live = false
        override var durationMs = 600_000L
        override var expectsProgress = false
        override var buffering = false
        override val bufferedMs = 0L
        var released = false
        val switches = mutableListOf<Extraction.Source>()
        override fun constrain(height: Int?, autoHeight: Int) = check(!released)
        override fun switchTo(source: Extraction.Source, audio: AudioTrack?) {
            check(!released) { "Switched a released player" }
            switches += source
        }
        var restarts = 0
        override fun restart() { restarts++ }
        override fun release() { released = true }
    }

    private class FakeCatalog : VideoCatalog {
        var extractor: suspend (ProfileId, Int) -> Extraction = { _, _ -> Extraction.Failure.NO_STREAM }
        var tracks: List<AudioTrack>? = emptyList()
        /** The video of the last extraction, for the sources that tests build. */
        var extracting = VideoId("dQw4w9WgXcQ")
        var lookups = 0
        var lookupDelay = 0L
        val extractions = mutableListOf<Pair<ProfileId, Int>>()
        var invalidations = 0
        var discards = 0
        val pauses = mutableListOf<String?>()
        var refusals = emptyMap<VideoId, String>()
        override fun refusal(videoId: VideoId) = refusals[videoId]
        override val search: SearchProvider get() = error("unused")
        override val comments: CommentProvider get() = error("unused")
        override val subscriptions: ChannelSource get() = error("unused")
        override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
            extractions += profile to maxHeight
            extracting = videoId
            return extractor(profile, maxHeight)
        }
        var related = emptyMap<VideoId, List<SearchVideo>>()
        override suspend fun watchInfo(videoId: VideoId) = related[videoId]?.let {
            WatchInfo(emptyList(), null, null, null, null, null, null, it)
        }
        override suspend fun audioTracks(videoId: VideoId): List<AudioTrack>? {
            lookups++
            delay(lookupDelay)
            return tracks
        }
        override suspend fun captions(videoId: VideoId): List<CaptionTrack>? = emptyList()
        override suspend fun storyboard(videoId: VideoId): Storyboard? = null
        override suspend fun downloads(videoId: VideoId, fresh: Boolean): DownloadOptions? = null
        override suspend fun read(file: MediaFile, from: Long, length: Int) = ByteArray(length)
        override suspend fun invalidateDetails(videoId: VideoId) { invalidations++ }
        override suspend fun prewarm() = Unit
        override suspend fun discardIdleConnections() { discards++ }
        override fun pauseForRateLimit(retryAfter: String?) { pauses += retryAfter }
    }

    private class FakeNetwork : NetworkMonitor {
        var online = true
        var id = Any()
        var connection = CompletableDeferred<Boolean>()
        override fun online() = online
        override fun current(): Any? = id.takeIf { online }
        override suspend fun awaitConnection() = connection.await()
    }

    private val catalog = FakeCatalog()
    private val network = FakeNetwork()
    private val players = mutableListOf<FakePlayer>()
    private val notices = mutableListOf<PlaybackNotice>()
    private val lines = mutableListOf<String>()
    private val problems = mutableListOf<String>()

    private fun direct(profile: ProfileId, height: Int = 1080) = Extraction.Direct(
        catalog.extracting, profile, "video$height", "audio", emptyMap(), height, listOf(1080, 720, 480), null,
    )

    private fun hls(profile: ProfileId) = Extraction.Hls(video, profile, "manifest", emptyMap(), null)

    private fun track(id: String) = AudioTrack(id, id, "audio-$id", null, emptyMap(), future)

    private val scopes = mutableListOf<CoroutineScope>()
    private var preferences = PlaybackPreferences()

    // Unlike backgroundScope, this work counts for advanceUntilIdle.
    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        try { body() } finally { scopes.forEach { it.cancel() } }
    }

    /** Runs work at once when already on the main thread, as Main.immediate does. */
    @OptIn(InternalCoroutinesApi::class)
    private class Immediate(private val main: TestDispatcher) : CoroutineDispatcher(), Delay by main {
        override fun isDispatchNeeded(context: CoroutineContext) = false
        override fun dispatch(context: CoroutineContext, block: Runnable) = main.dispatch(context, block)
    }

    private fun TestScope.controller(
        profiles: List<ProfileId> = listOf(a, b, c), dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
    ) = PlaybackController(
        catalog,
        { source, audio, start, events -> FakePlayer(source, audio, start, events).also { players += it } },
        PlaybackSettings(profiles),
        CoroutineScope(dispatcher + SupervisorJob()).also { scopes += it },
        network,
        elapsed = { testScheduler.currentTime },
        now = { Instant.fromEpochMilliseconds(0) },
        notify = { notices += it },
        log = { level, line ->
            lines += line
            if (level != LogLevel.INFO) problems += "${level.mark} $line"
        },
        preferences = { preferences },
    )

    // The log must tell where a video came from, what the viewer saw and how it ended.
    @Test
    fun logTellsHowEachVideoStartedAndEnded() = test {
        val labels = mutableListOf<String>()
        catalog.extractor = { profile, _ ->
            labels += labelled("")
            if (lines.any { "from=search" in it }) Extraction.Failure.RESTRICTED else direct(profile)
        }
        val playback = controller()
        playback.select(video, "feed")
        runCurrent()
        players.last().positionMs = 5_000
        players.last().events.firstFrame()
        players.last().events.ended()
        playback.select(video, "search")
        runCurrent()
        playback.select(null, "user")
        fun line(session: Int, text: String) = assertTrue(
            lines.any { it.startsWith("session=$session ") && text in it }, "$text in $lines")
        line(1, "open from=feed")
        line(1, "ended positionMs=5000")
        line(1, "end by=anotherVideo positionMs=5000 durationMs=600000 firstFrame=true")
        line(2, "open from=search")
        line(2, "shown=error kind=RESTRICTED")
        line(2, "end by=user")
        assertTrue("error=RESTRICTED" in lines.last(), lines.last())
        // What the viewer saw is an error. The first video had no problem at all.
        assertEquals("E session=2 attempt=1 shown=error kind=RESTRICTED", problems.last())
        assertTrue(problems.none { "session=1 " in it }, "$problems")
        assertEquals(listOf("session=1 attempt=1 ", "session=2 attempt=1 "), labels)
    }

    private fun row(id: String, upcoming: Boolean = false) =
        SearchVideo(VideoId(id), "Title $id", null, null, null, null, false, null, upcoming)
    private val first = row("first123456")
    private val second = row("second12345")
    private val third = row("third123456")

    private fun TestScope.watching(playback: PlaybackController): VideoId? {
        runCurrent()
        players.last().events.firstFrame()
        advanceTimeBy(300)
        runCurrent()
        return playback.state.value.video
    }

    // Recommendations usually point back at each other. Next must not bounce between two videos.
    @Test
    fun nextOpensTheFirstRecommendationNotPlayedYet() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(first.id to listOf(row("upcoming123", upcoming = true), row("members1234").copy(members = true), second, third),
            second.id to listOf(first, third), third.id to listOf(first, second))
        val playback = controller()
        playback.select(first.id, "feed", first)
        playback.next()
        assertEquals(first.id, playback.state.value.video, "Next waits for the recommendations")
        watching(playback)
        playback.next()
        assertEquals(second, playback.state.value.row)
        assertEquals(second.id, watching(playback))
        playback.next()
        assertEquals(third.id, watching(playback))
        // Everything was played: start again from the first recommendation.
        assertEquals(first, playback.state.value.next)
    }

    @Test
    fun previousRestartsOrReturnsLikeMediaPlayers() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(first.id to listOf(second), second.id to listOf(third))
        val playback = controller()
        playback.select(first.id, "feed", first)
        watching(playback)
        playback.previous()
        assertEquals(1, players.last().restarts, "Nothing was played before")
        assertTrue(lines.none { "end by=" in it })
        playback.next()
        watching(playback)
        players.last().positionMs = 3_001
        playback.previous()
        assertEquals(second.id, playback.state.value.video)
        assertEquals(1, players.last().restarts)
        players.last().positionMs = 3_000
        playback.previous()
        assertEquals(first, playback.state.value.row)
        assertEquals(listOf("next", "previous"), lines.filter { "end by=" in it }.map { it.substringAfter("by=").substringBefore(' ') })
        assertNull(playback.state.value.previous)
        watching(playback)
        assertEquals(second, playback.state.value.next)
        playback.select(null)
        assertEquals(PlaybackState(), playback.state.value)
        playback.select(third.id)
        assertNull(playback.state.value.previous, "Closing the player forgets the history")
    }

    @Test
    fun nextAndPreviousReturnToThePlaceInTheVideo() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(first.id to listOf(second), second.id to listOf(third))
        val playback = controller()
        fun start() = players.last().start.positionMs
        playback.select(first.id, "feed", first)
        watching(playback)
        players.last().positionMs = 200_000
        playback.next()
        assertEquals(second.id, watching(playback))
        assertEquals(0, start())
        players.last().positionMs = 2_000
        playback.previous()
        // Leaving again before the video has loaded keeps the place.
        playback.next()
        assertEquals(second.id, watching(playback))
        assertEquals(2_000, start())
        playback.previous()
        assertEquals(first.id, watching(playback))
        assertEquals(200_000, start())
        // A video chosen in a list starts over, and so does one that was left at its end.
        playback.select(second.id, "feed", second)
        watching(playback)
        assertEquals(0, start())
        playback.previous()
        watching(playback)
        assertEquals(200_000, start())
        players.last().positionMs = 591_000
        playback.next()
        watching(playback)
        playback.previous()
        assertEquals(first.id, watching(playback))
        assertEquals(0, start())
    }

    @Test
    fun placesAreForgottenForLiveBroadcastsAndClosedPlayers() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(first.id to listOf(second), second.id to listOf(first))
        val playback = controller()
        playback.select(first.id, "feed", first)
        watching(playback)
        players.last().run { positionMs = 200_000; live = true }
        playback.next()
        watching(playback)
        playback.previous()
        assertEquals(first.id, watching(playback))
        assertEquals(0, players.last().start.positionMs)
        players.last().positionMs = 200_000
        playback.next()
        watching(playback)
        playback.select(null)
        playback.select(second.id, "feed", second)
        watching(playback)
        playback.next()
        assertEquals(first.id, watching(playback))
        assertEquals(0, players.last().start.positionMs)
    }

    /** Two videos per page, as the playlist page and the queue share them. */
    private inner class FakeQueue(private val rows: List<SearchVideo>, private val scope: CoroutineScope) : PlayQueue, SearchProvider {
        override val playlist = Playlist("PL123456789012", "Course", null, null, null)
        private val results = SearchResults(Feed.Contents(playlist))
        override val pages get() = results.pages
        var requests = 0
        var offline = false
        private var loading: Job? = null
        // One request at a time and a failure without a trace in the pages, as on the playlist page.
        override fun request() = loading?.takeIf { it.isActive } ?: scope.launch {
            try { results.load(this@FakeQueue) } catch (_: SearchFailure) {}
        }.also { loading = it }
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun page(feed: Feed, continuation: String?): SearchPage {
            requests++
            if (offline) throw SearchFailure(SearchProblem.NETWORK)
            val end = (continuation?.toInt() ?: 0) + 2
            return SearchPage(rows.subList(end - 2, minOf(end, rows.size)), end.takeIf { it < rows.size }?.toString())
        }
    }

    private suspend fun TestScope.queue(vararg rows: SearchVideo) = FakeQueue(rows.toList(), this).also { it.request(); advanceUntilIdle() }

    @Test
    fun playlistDecidesNextAndPreviousAndEnds() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = listOf(first, second, third).associate { it.id to listOf(row("other123456")) }
        val playback = controller()
        val queue = queue(first, row("upcoming123", upcoming = true), row("members1234").copy(members = true), second, third)
        playback.select(row("before12345").id, "feed", row("before12345"))
        watching(playback)
        playback.select(first.id, "playlist", first, queue)
        assertEquals(1, playback.state.value.place?.number, "Known at once")
        assertNull(playback.state.value.previous, "The first video starts over")
        watching(playback)
        assertEquals(second, playback.state.value.next)
        assertEquals(5, playback.state.value.place?.size, "The next page loads before the loaded videos run out")
        assertEquals(false, playback.state.value.place?.more)
        assertEquals(3, queue.requests)
        playback.next()
        assertEquals(second.id, watching(playback))
        playback.next()
        assertEquals(third.id, watching(playback))
        assertEquals(5, playback.state.value.place?.number)
        assertNull(playback.state.value.next, "Recommendations do not continue a playlist")
        playback.previous()
        assertEquals(second.id, watching(playback))
        assertEquals(third, playback.state.value.next)
        assertEquals(3, queue.requests)
    }

    // Such a tail used to load the whole playlist while the video started.
    @Test
    fun manyLockedVideosDoNotLoadTheWholePlaylist() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val locked = (10..59).map { row("members12$it").copy(members = true) }
        val playback = controller()
        val queue = queue(*(listOf(first) + locked + second).toTypedArray())
        playback.select(first.id, "playlist", first, queue)
        watching(playback)
        assertTrue(queue.requests <= 7, "${queue.requests}")
        assertNull(playback.state.value.next)
        // Each tap looks a few pages further, until it finds the video.
        repeat(5) { if (playback.state.value.video == first.id) { playback.next(); watching(playback) } }
        assertEquals(second.id, playback.state.value.video)
    }

    @Test
    fun playlistGoesOnWhenAVideoEnds() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = listOf(first, second, third).associate { it.id to listOf(row("other123456")) }
        val playback = controller()
        fun TestScope.end(): VideoId? {
            players.last().events.ended()
            return watching(playback)
        }
        playback.select(first.id, "feed", first)
        watching(playback)
        assertEquals(first.id, end(), "Recommendations never start on their own")
        playback.select(first.id, "playlist", first, queue(first, second, third))
        watching(playback)
        players.last().playWhenReady = false
        assertEquals(first.id, end(), "Paused and dragged to the end")
        players.last().playWhenReady = true
        assertEquals(second.id, end())
        assertTrue(lines.any { "end by=autoplay" in it } && lines.any { "open from=autoplay" in it }, "$lines")
        preferences = PlaybackPreferences(autoplay = false)
        assertEquals(second.id, end())
        preferences = PlaybackPreferences()
        assertEquals(third.id, end())
        assertEquals(third.id, end(), "The playlist ended")
    }

    @Test
    fun autoplayKeepsSpeedAndMute() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        playback.select(first.id, "playlist", first, queue(first, second, third))
        watching(playback)
        playback.speed = 1.5f
        players.last().muted = true
        players.last().events.ended()
        assertEquals(second.id, watching(playback))
        assertEquals(1.5f to true, players.last().start.run { speed to muted })
        playback.next()
        assertEquals(third.id, watching(playback))
        assertEquals(1f to false, players.last().start.run { speed to muted }, "A tap starts afresh")
    }

    @Test
    fun rewatchingWhileThePageLoadsStaysOnTheVideo() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        for (rewatched in listOf(true, false)) {
            val playback = controller()
            val queue = queue(first, second, third)
            queue.offline = true
            playback.select(second.id, "playlist", second, queue)
            watching(playback)
            queue.offline = false
            players.last().events.ended()
            players.last().expectsProgress = rewatched
            assertEquals(if (rewatched) second.id else third.id, watching(playback))
            playback.close()
        }
    }

    @Test
    fun nextWorksWhileAutoplayWaitsForThePage() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        val queue = queue(first, second, third)
        queue.offline = true
        playback.select(second.id, "playlist", second, queue)
        watching(playback)
        queue.offline = false
        players.last().events.ended()
        players.last().expectsProgress = true
        playback.next()
        assertEquals(third.id, watching(playback))
    }

    @Test
    fun videoOfALinkOpenedOfflineStillJoinsItsPlaylist() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        network.online = false
        val queue = FakeQueue(listOf(first, second), this).apply { offline = true }
        playback.select(second.id, "sharedLink", null, queue)
        runCurrent()
        network.online = true
        queue.offline = false
        network.connection.complete(true)
        watching(playback)
        assertEquals(2, playback.state.value.place?.number)
    }

    // The video of a link starts before its playlist is loaded, and may be on a later page of it.
    @Test
    fun videoOfALinkJoinsItsPlaylistOnceFound() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(third.id to listOf(row("other123456")))
        val playback = controller()
        val queue = FakeQueue(listOf(first, second, third, row("fourth12345")), this)
        playback.select(third.id, "sharedLink", null, queue)
        assertNull(playback.state.value.place)
        watching(playback)
        assertEquals(3, playback.state.value.place?.number)
        assertEquals("fourth12345", playback.state.value.next?.id?.value)
        assertEquals(second, playback.state.value.previous)
        assertEquals(2, queue.requests)
        assertEquals(1, players.size, "Finding the place does not restart the video")
    }

    @Test
    fun videoOfALinkPlaysAloneWithoutItsPlaylist() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val other = row("other123456")
        catalog.related = mapOf(third.id to listOf(other))
        val playback = controller()
        val private = FakeQueue(listOf(first, third), this).apply { offline = true }
        playback.select(third.id, "sharedLink", null, private)
        watching(playback)
        assertNull(playback.state.value.place)
        assertEquals(other, playback.state.value.next)
        assertEquals(1, private.requests, "A refused playlist is not asked for again")
        val long = FakeQueue((10..40).map { row("video0000$it") }, this)
        playback.select(third.id, "sharedLink", null, long)
        watching(playback)
        assertNull(playback.state.value.place)
        assertEquals(5, long.requests, "The search for the place is limited")
    }

    @Test
    fun recommendationLeavesThePlaylistAndPreviousReturnsToIt() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val other = row("other123456")
        catalog.related = mapOf(other.id to listOf(first))
        val playback = controller()
        playback.select(second.id, "playlist", second, queue(first, second, third))
        watching(playback)
        playback.select(other.id, "recommended", other)
        watching(playback)
        assertNull(playback.state.value.place)
        assertEquals(first, playback.state.value.next)
        playback.previous()
        assertEquals(second.id, playback.state.value.video)
        assertEquals(2, playback.state.value.place?.number)
        assertEquals(third, playback.state.value.next)
        watching(playback)
        playback.previous()
        assertEquals(first.id, watching(playback))
    }

    @Test
    fun nextLoadsThePlaylistPageThatFailedBefore() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        val queue = queue(first, second, third)
        queue.offline = true
        playback.select(second.id, "playlist", second, queue)
        watching(playback)
        assertNull(playback.state.value.next)
        assertTrue(playback.state.value.hasNext, "The button stays enabled")
        playback.next()
        assertEquals(second.id, watching(playback), "Still offline")
        queue.offline = false
        playback.next()
        assertEquals(third.id, watching(playback))
        assertFalse(playback.state.value.hasNext)
        val requests = queue.requests
        playback.next()
        assertEquals(third.id, watching(playback), "The playlist ended")
        assertEquals(requests, queue.requests)
    }

    // The page arrives while its request is still finishing, and that request blocks another one.
    @Test
    fun pageWithNothingToPlayIsFollowedByTheNextOne() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller(dispatcher = Immediate(StandardTestDispatcher(testScheduler)))
        fun soon(id: String) = row(id, upcoming = true)
        val queue = queue(first, soon("upcoming001"), soon("upcoming002"), soon("upcoming003"), second)
        playback.select(first.id, "playlist", first, queue)
        watching(playback)
        assertEquals(second, playback.state.value.next)
        assertEquals(3, queue.requests)
    }

    // The video may already play from the feed when it is tapped in a playlist.
    @Test
    fun followingAPlaylistDoesNotRestartTheVideo() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        playback.select(first.id, "feed", first)
        watching(playback)
        playback.follow(queue(first, second))
        assertEquals(second, playback.state.value.next)
        assertEquals(1, players.size)
        playback.select(null)
        assertEquals(PlaybackState(), playback.state.value)
    }

    // YouTube reorders recommendations on every load, so asking again would open something else.
    @Test
    fun nextReturnsToTheVideosThatPreviousLeft() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(first.id to listOf(second), second.id to listOf(third))
        val playback = controller()
        playback.select(first.id, "feed", first)
        watching(playback)
        playback.next()
        watching(playback)
        playback.next()
        watching(playback)
        catalog.related = listOf(first, second, third).associate { it.id to listOf(row("other123456")) }

        // Quick taps, before the videos load.
        playback.previous()
        playback.previous()
        assertEquals(first.id, playback.state.value.video)
        assertEquals(second, playback.state.value.next, "Known at once")
        watching(playback)
        assertEquals(second, playback.state.value.next, "New recommendations do not replace it")
        playback.next()
        playback.next()
        assertEquals(third.id, watching(playback))
        assertEquals(second, playback.state.value.previous)
        assertEquals(VideoId("other123456"), playback.state.value.next?.id)

        // Choosing another video starts a new path, as in a browser.
        playback.previous()
        playback.select(first.id, "recommended", first)
        watching(playback)
        assertEquals(VideoId("other123456"), playback.state.value.next?.id)
    }

    // Hidden playback decodes no video, so no first frame comes. The lock screen still needs next.
    @Test
    fun nextIsKnownWithoutARenderedFrame() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(first.id to listOf(second))
        val playback = controller()
        playback.select(first.id, "next", first)
        runCurrent()
        players.last().expectsProgress = true
        players.last().events.stateChanged()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(second, playback.state.value.next)
    }

    // A video that never opened would be a dead end on the way back.
    @Test
    fun previousSkipsVideosThatFailedToOpen() = test {
        var broken = false
        catalog.extractor = { profile, _ -> if (broken) Extraction.Failure.RESTRICTED else direct(profile) }
        val playback = controller()
        playback.select(first.id, "feed", first)
        runCurrent()
        broken = true
        playback.select(second.id, "feed", second)
        runCurrent()
        playback.select(third.id, "feed", third)
        assertEquals(first, playback.state.value.previous)
    }

    // Otherwise next would offer the same dead end again and again.
    @Test
    fun nextSkipsVideosThatFailedToOpen() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.related = mapOf(first.id to listOf(second, third))
        val playback = controller()
        playback.select(first.id, "feed", first)
        watching(playback)
        catalog.extractor = { _, _ -> Extraction.Failure.RESTRICTED }
        playback.next()
        runCurrent()
        assertNotNull(playback.state.value.failure)
        catalog.extractor = { profile, _ -> direct(profile) }
        playback.previous()
        watching(playback)
        assertEquals(first.id, playback.state.value.video)
        assertEquals(third, playback.state.value.next)
    }

    @Test
    fun nextSkipsVideosLeftByPreviousAndThenByAChoice() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val other = row("other123456")
        catalog.related = mapOf(first.id to listOf(second), third.id to listOf(second, other))
        val playback = controller()
        playback.select(first.id, "feed", first)
        watching(playback)
        playback.next()
        watching(playback)
        playback.previous()
        watching(playback)
        playback.select(third.id, "feed", third)
        watching(playback)
        assertEquals(other, playback.state.value.next, "The second video was played already")
    }

    @Test
    fun previousRestartsAVideoThatIsReconnecting() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        playback.select(first.id, "feed", first)
        watching(playback)
        playback.select(second.id, "feed", second)
        watching(playback)
        players.last().positionMs = 1_800_000
        network.online = false
        players.last().events.failed(PlaybackProblem.ACCESS, "HTTP 403", 403, null)
        runCurrent()
        assertNull(playback.state.value.player)
        playback.previous()
        assertEquals(second.id, playback.state.value.video)
        network.online = true
        network.connection.complete(true)
        runCurrent()
        assertEquals(0, players.last().start.positionMs)
    }

    @Test
    fun autoQualityFollowsThePreferenceForTheNextVideo() = test {
        catalog.extractor = { profile, height -> direct(profile, height) }
        val playback = controller()
        playback.select(video)
        runCurrent()
        preferences = PlaybackPreferences(autoHeight = 720)
        playback.select(video)
        runCurrent()
        assertEquals(listOf(a to 1080, a to 720), catalog.extractions)
        assertEquals(720, players.last().start.autoHeight)
    }

    // The default keeps the original audio and starts without a lookup.
    @Test
    fun localAudioPreferenceStartsWithADubInThatLanguage() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.tracks = listOf(AudioTrack("en.4", "English original", "en", null, emptyMap(), future, original = true),
            AudioTrack("ru.3", "Russian", "ru", null, emptyMap(), future))
        val playback = controller()
        playback.select(video)
        runCurrent()
        assertNull(players.last().audio)
        assertEquals(0, catalog.lookups)
        preferences = PlaybackPreferences(audioLanguage = "ru")
        playback.select(video)
        runCurrent()
        assertEquals("ru.3", players.last().audio?.id)
        // A recovery keeps the choice without another lookup, and a manual choice wins.
        playback.selectAudio(null)
        players.last().events.failed(PlaybackProblem.DECODER, "DECODER")
        runCurrent()
        assertNull(players.last().audio)
        assertEquals(1, catalog.lookups)
        preferences = PlaybackPreferences(audioLanguage = "en")
        playback.select(video)
        runCurrent()
        assertNull(players.last().audio)
    }

    // A slow dub lookup must not cost the resolved source; the next load tries the dub again.
    @Test
    fun slowDubLookupStartsTheOriginalAndTriesAgainLater() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        catalog.tracks = listOf(AudioTrack("en.4", "English original", "en", null, emptyMap(), future, original = true),
            AudioTrack("ru.3", "Russian", "ru", null, emptyMap(), future))
        catalog.lookupDelay = 60_000
        preferences = PlaybackPreferences(audioLanguage = "ru")
        val playback = controller()
        playback.select(video)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, players.size)
        assertNull(players.last().audio)
        assertNull(playback.state.value.failure)
        catalog.lookupDelay = 0
        players.last().events.failed(PlaybackProblem.DECODER, "DECODER")
        runCurrent()
        assertEquals("ru.3", players.last().audio?.id)
    }

    @Test
    fun lateQualityResultCannotTouchTheReplacementPlayer() = test {
        val slow = CompletableDeferred<Unit>()
        catalog.extractor = { profile, height ->
            if (height == 480) slow.await()
            direct(profile, height)
        }
        catalog.tracks = listOf(track("ru"))
        val playback = controller()
        playback.select(video)
        runCurrent()
        assertEquals(listOf("ru"), playback.audioTracks()?.map { it.id })
        playback.selectAudio("ru")
        val dubbed = players.last()
        assertEquals("ru", dubbed.audio?.id)
        playback.quality(480)
        runCurrent()
        dubbed.events.failed(PlaybackProblem.DECODER, "DECODER")
        val original = players.last()
        assertNotSame(dubbed, original)
        assertNull(original.audio)
        slow.complete(Unit)
        advanceUntilIdle()
        assertTrue(dubbed.switches.isEmpty())
        assertTrue(original.switches.isEmpty())
        assertSame(original.source, playback.source)
        assertNull(playback.state.value.height)
        assertEquals(listOf(PlaybackNotice.AUDIO_FALLBACK), notices)
    }

    @Test
    fun qualityChangeSwapsMediaOnTheSamePlayer() = test {
        catalog.extractor = { profile, height -> direct(profile, height) }
        val playback = controller()
        playback.select(video)
        runCurrent()
        playback.quality(720)
        advanceUntilIdle()
        val player = players.single()
        assertEquals(720, (player.switches.single() as Extraction.Direct).height)
        assertEquals(720, playback.state.value.height)
        assertEquals(720, playback.snapshot()?.height)
    }

    private fun vertical(profile: ProfileId, maxHeight: Int): Extraction.Direct {
        val heights = listOf(640, 854, 1280, 1920, 2560)
        val height = heights.last { it <= maxHeight }
        return Extraction.Direct(video, profile, "video$height", "audio", emptyMap(), height, heights, null, width = height * 9 / 16)
    }

    @Test
    fun autoLimitsTheShortSideOfAVerticalVideo() = test {
        catalog.extractor = ::vertical
        val playback = controller()
        playback.select(video)
        advanceUntilIdle()
        assertEquals(1920, (playback.source as Extraction.Direct).height)
        assertEquals(listOf(a to 1080, a to 1920), catalog.extractions)
        // A quality from the menu is an exact height. Auto then finds the limit again.
        playback.quality(854)
        advanceUntilIdle()
        assertEquals(854, (playback.source as Extraction.Direct).height)
        playback.quality(null)
        advanceUntilIdle()
        assertEquals(1920, (playback.source as Extraction.Direct).height)
        assertNull(playback.state.value.height)
    }

    @Test
    fun shortsGetTheRightHeightFromOneRequest() = test {
        catalog.extractor = ::vertical
        val row = SearchVideo(video, "Clip", null, null, null, null, live = false, detail = null, short = true)
        for (open in listOf<PlaybackController.() -> Unit>({ select(video, row = row) }, { select(video, short = true) })) {
            catalog.extractions.clear()
            val playback = controller()
            playback.open()
            advanceUntilIdle()
            assertEquals(1920, (playback.source as Extraction.Direct).height)
            assertEquals(listOf(a to 1920), catalog.extractions)
            playback.quality(854)
            advanceUntilIdle()
            playback.quality(null)
            advanceUntilIdle()
            assertEquals(listOf(a to 1920, a to 854, a to 1920), catalog.extractions)
            playback.close()
        }
        preferences = PlaybackPreferences(autoHeight = Int.MAX_VALUE)
        val playback = controller()
        playback.select(video, short = true)
        advanceUntilIdle()
        assertEquals(2560, (playback.source as Extraction.Direct).height)
    }

    @Test
    fun shortsLinkOfAnotherShapeStaysWithinTheLimit() = test {
        // Any video opens by such a link, and a Short may be square.
        for (ratio in listOf(16f / 9, 1f)) {
            catalog.extractions.clear()
            catalog.extractor = { profile, maxHeight ->
                val heights = listOf(480, 720, 1080, 1440, 2160)
                val height = heights.last { it <= maxHeight }
                Extraction.Direct(video, profile, "video$height", "audio", emptyMap(), height, heights, null, width = (height * ratio).toInt())
            }
            val playback = controller()
            playback.select(video, short = true)
            advanceUntilIdle()
            assertEquals(1080, (playback.source as Extraction.Direct).height)
            assertEquals(listOf(a to 1920, a to 1080), catalog.extractions)
            playback.close()
        }
    }

    /** An extractor for a video of one shape: the best of [sizes] within the height it is asked for. */
    private fun shape(vararg sizes: Pair<Int, Int>): suspend (ProfileId, Int) -> Extraction = { profile, maxHeight ->
        val (width, height) = sizes.last { it.second <= maxHeight }
        Extraction.Direct(video, profile, "video$height", "audio", emptyMap(), height, sizes.map { it.second }, null, width = width)
    }

    // 2560x1072 is below 1080 lines, yet YouTube calls it 1440p.
    @Test
    fun autoLimitsTheNamedQualityOfAWidescreenVideo() = test {
        catalog.extractor = shape(1280 to 536, 1920 to 804, 2560 to 1072, 3840 to 1608)
        for ((limit, height, requests) in listOf(
            Triple(720, 536, listOf(720)), Triple(1080, 804, listOf(1080, 804)), Triple(1440, 1072, listOf(1440)),
            Triple(Int.MAX_VALUE, 1608, listOf(Int.MAX_VALUE)),
        )) {
            catalog.extractions.clear()
            preferences = PlaybackPreferences(autoHeight = limit)
            val playback = controller()
            playback.select(video)
            advanceUntilIdle()
            assertEquals(height, (playback.source as Extraction.Direct).height, "limit $limit")
            assertEquals(requests.map { a to it }, catalog.extractions, "limit $limit")
            playback.close()
        }
    }

    @Test
    fun returningToAutoLeavesAManualQualityThatHappensToMatchTheLimit() = test {
        val cases = listOf(
            // 2:3, where the 720p rendition is 1080 high.
            Triple(shape(480 to 720, 720 to 1080, 1080 to 1620), false, 1080 to 1620),
            // 3:4, where the 1440p rendition is as high as a 9:16 one in 1080p.
            Triple(shape(720 to 960, 1080 to 1440, 1440 to 1920), true, 1920 to 1440),
        )
        for ((extractor, short, heights) in cases) {
            catalog.extractor = extractor
            val playback = controller()
            playback.select(video, short = short)
            advanceUntilIdle()
            assertEquals(heights.second, (playback.source as Extraction.Direct).height)
            playback.quality(heights.first)
            advanceUntilIdle()
            assertEquals(heights.first, (playback.source as Extraction.Direct).height)
            playback.quality(null)
            advanceUntilIdle()
            assertEquals(heights.second, (playback.source as Extraction.Direct).height)
            playback.close()
        }
    }

    @Test
    fun reloadingAVerticalVideoNeedsOneRequest() = test {
        catalog.extractor = ::vertical
        val playback = controller()
        playback.select(video)
        advanceUntilIdle()
        catalog.extractions.clear()
        playback.retry()
        advanceUntilIdle()
        assertEquals(1920, (playback.source as Extraction.Direct).height)
        assertEquals(listOf(a to 1920), catalog.extractions)
        // The next video may have any shape.
        catalog.extractions.clear()
        playback.select(first.id, row = first)
        advanceUntilIdle()
        assertEquals(a to 1080, catalog.extractions.first())
    }

    @Test
    fun betterStreamThatTakesTheRestOfTheTimeDoesNotLoseTheFirst() = test {
        catalog.extractor = { profile, height ->
            delay(if (height == 1920) 6_000 else 31_000)
            vertical(profile, height)
        }
        val playback = controller()
        playback.select(video)
        advanceUntilIdle()
        assertNull(playback.state.value.failure)
        assertEquals(854, (playback.source as Extraction.Direct).height)
    }

    @Test
    fun verticalVideoPlaysLowerWhenTheBetterStreamIsSlowOrFails() = test {
        for (slow in listOf(true, false)) {
            catalog.extractor = { profile, height ->
                if (height == 1920) { if (slow) awaitCancellation() else Extraction.Failure.NO_STREAM } else vertical(profile, height)
            }
            val playback = controller()
            playback.select(video)
            advanceUntilIdle()
            assertEquals(854, (playback.source as Extraction.Direct).height)
            playback.close()
        }
    }

    @Test
    fun slowRefreshAfterAccessFailureFallsBackToTheNextProfile() = test {
        var refreshing = false
        catalog.extractor = { profile, _ ->
            if (profile == a && refreshing) awaitCancellation()
            if (profile == a) hls(profile) else direct(profile)
        }
        val playback = controller()
        playback.select(video)
        runCurrent()
        refreshing = true
        players.single().positionMs = 42_000
        players.single().events.failed(PlaybackProblem.ACCESS, "HTTP 403", 403)
        assertTrue(players.single().released)
        assertEquals(PlaybackState(video = video, page = players.single().source), playback.state.value.copy(player = null))
        advanceTimeBy(7_999)
        assertEquals(1, players.size)
        advanceUntilIdle()
        assertEquals(listOf(a, a, b), catalog.extractions.map { it.first })
        assertEquals(1, catalog.invalidations)
        assertEquals(b, players.last().source.profile)
        assertEquals(42_000, players.last().start.positionMs)
        assertSame(players.last(), playback.state.value.player)
    }

    @Test
    fun directAccessFailureFallsBackAtOnceAndDemotesDirectForTheNextVideo() = test {
        catalog.extractor = { profile, _ -> if (profile == a) direct(profile) else hls(profile) }
        val playback = controller()
        playback.select(video)
        runCurrent()
        players.single().positionMs = 42_000
        players.single().events.failed(PlaybackProblem.ACCESS, "HTTP 403", 403)
        runCurrent()
        assertEquals(listOf(a, b), catalog.extractions.map { it.first })
        assertEquals(42_000, players.last().start.positionMs)
        catalog.extractions.clear()
        playback.select(VideoId("b1234567890"))
        runCurrent()
        assertEquals(b, catalog.extractions.first().first)
    }

    @Test
    fun waitsForTheNetworkBeforeResolving() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        network.online = false
        val playback = controller()
        playback.select(video)
        runCurrent()
        assertTrue(playback.state.value.waitingForNetwork)
        assertTrue(catalog.extractions.isEmpty())
        network.online = true
        network.connection.complete(true)
        runCurrent()
        assertFalse(playback.state.value.waitingForNetwork)
        assertEquals(1, catalog.discards)
        assertEquals(1, players.size)
    }

    @Test
    fun stallWatchdogRunsOnlyWhilePlaybackShouldAdvance() = test {
        catalog.extractor = { profile, _ -> hls(profile) }
        val playback = controller()
        playback.select(video)
        runCurrent()
        val paused = players.single()
        advanceTimeBy(60_000)
        assertEquals(1, players.size)
        paused.expectsProgress = true
        paused.events.stateChanged()
        advanceTimeBy(14_000)
        runCurrent()
        assertEquals(1, players.size)
        // Progress at 74 s is observed on the next one-second check, so the stall ends at 90 s.
        paused.positionMs = 1_000
        advanceTimeBy(14_900)
        assertFalse(paused.released)
        advanceTimeBy(1_200)
        assertTrue(paused.released)
        assertEquals(listOf(a, a), catalog.extractions.map { it.first })
        assertEquals(0, catalog.invalidations)
    }

    @Test
    fun rateLimitStopsRecoveryAndPausesTheApi() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        playback.select(video)
        runCurrent()
        players.single().events.failed(PlaybackProblem.RATE_LIMIT, "HTTP 429", 429, "120")
        advanceUntilIdle()
        assertEquals(listOf<String?>("120"), catalog.pauses)
        val failure = assertNotNull(playback.state.value.failure)
        assertEquals(PlaybackFailure.Kind.RATE_LIMITED, failure.kind)
        assertFalse(failure.retryable)
        assertEquals(1, catalog.extractions.size)
        assertNull(playback.state.value.player)
    }

    @Test
    fun failuresOfAVideoCarryTheExplanationFromYouTube() = test {
        catalog.refusals = mapOf(video to "For members")
        for ((result, reason) in listOf(
            Extraction.Failure.NO_STREAM to "For members", Extraction.Failure.RESTRICTED to "For members",
            // Not about the video.
            Extraction.Failure.RATE_LIMITED to null,
        )) {
            catalog.extractor = { _, _ -> result }
            val playback = controller(listOf(a))
            playback.select(video)
            advanceUntilIdle()
            assertEquals(reason, playback.state.value.failure?.reason)
        }
    }

    @Test
    fun resolutionFailuresBecomeTypedFailures() = test {
        for ((result, kind) in listOf(
            Extraction.Failure.RESTRICTED to PlaybackFailure.Kind.RESTRICTED,
            Extraction.Failure.NO_STREAM to PlaybackFailure.Kind.UNAVAILABLE,
        )) {
            catalog.extractor = { _, _ -> result }
            val playback = controller(listOf(a))
            playback.select(video)
            advanceUntilIdle()
            assertEquals(kind, playback.state.value.failure?.kind)
        }
    }

    @Test
    fun restoreKeepsTheSavedProfileOrderAndPosition() = test {
        catalog.extractor = { profile, _ -> if (profile == b) direct(profile) else Extraction.Failure.NO_STREAM }
        val playback = controller()
        playback.restore(PlaybackSnapshot(video, 7_000, false, 720, true, 1.5f, null, listOf(b, a, c), b, b))
        runCurrent()
        assertEquals(listOf(b to 720), catalog.extractions)
        val player = players.single()
        assertEquals(PlayerStart(7_000, false, 1.5f, true, 720, 1080), player.start)
        val saved = assertNotNull(playback.snapshot())
        assertEquals(listOf(b, a, c), saved.profiles)
        assertEquals(b, saved.startAt)
        assertEquals(b, saved.refreshed)
        assertEquals(1.5f, saved.speed)
    }

    @Test
    fun audioLookupFailureIsDistinctFromNoAlternatives() = test {
        catalog.extractor = { profile, _ -> direct(profile) }
        val playback = controller()
        playback.select(video)
        runCurrent()
        catalog.tracks = null
        assertNull(playback.audioTracks())
        catalog.tracks = emptyList()
        assertEquals(emptyList(), playback.audioTracks())
    }

    @Test
    fun closingTheVideoCancelsPendingWork() = test {
        catalog.extractor = { _, _ -> awaitCancellation() }
        val playback = controller()
        playback.select(video)
        runCurrent()
        playback.select(null)
        advanceUntilIdle()
        assertEquals(PlaybackState(), playback.state.value)
        assertTrue(players.isEmpty())
        assertNull(playback.snapshot())
    }
}
