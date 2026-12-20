package io.github.artogai.graypipe.core

import io.github.artogai.graypipe.core.Extraction.Failure
import kotlin.test.*
import kotlinx.coroutines.*

class PlaybackResolverTest {
    private val video = VideoId("a1234567890")
    private val first = ProfileId("first")
    private val backup = ProfileId("backup")
    private val calls = mutableListOf<ProfileId>()

    private fun source(profile: ProfileId) = Extraction.Direct(
        video, profile, "video", "audio", emptyMap(), 720, listOf(720), null,
    )

    private fun resolver(answer: suspend (ProfileId) -> Extraction): PlaybackResolver {
        val extractor = VideoExtractor { id, profile, height ->
            assertEquals(video, id)
            assertEquals(720, height)
            calls += profile
            answer(profile)
        }
        return OrderedPlaybackResolver(extractor, listOf(first, first, backup))
    }

    @Test
    fun stopsOnFirstSuccess() = runBlocking {
        val result = resolver { source(it) }.resolve(video, 720)
        assertEquals(first, assertIs<Extraction.Direct>(result).profile)
        assertEquals(listOf(first), calls)
    }

    @Test
    fun profileFailuresTryEachDistinctCandidateInOrder() = runBlocking {
        for (failure in listOf(Failure.NO_STREAM, Failure.UNSUPPORTED_PROFILE, Failure.PROFILE_MISMATCH)) {
            calls.clear()
            val result = resolver { if (it == first) failure else source(it) }.resolve(video, 720)
            assertEquals(backup, assertIs<Extraction.Direct>(result).profile)
            assertEquals(listOf(first, backup), calls)
        }
    }

    @Test
    fun exhaustionReturnsLastFailure() = runBlocking {
        val result = resolver { if (it == first) Failure.NO_STREAM else Failure.PROFILE_MISMATCH }
            .resolve(video, 720)
        assertEquals<Extraction>(Failure.PROFILE_MISMATCH, result)
        assertEquals(listOf(first, backup), calls)
    }

    @Test
    fun stopsOnRateLimitEvenAfterFirstProfileFails() = runBlocking {
        val result = resolver { if (it == first) Failure.NO_STREAM else Failure.RATE_LIMITED }
            .resolve(video, 720)
        assertEquals<Extraction>(Failure.RATE_LIMITED, result)
        assertEquals(listOf(first, backup), calls)
    }

    @Test
    fun sharedOrUnclassifiedFailuresDoNotRotateProfiles() = runBlocking {
        for (failure in listOf(Failure.RATE_LIMITED, Failure.NETWORK, Failure.RESTRICTED, Failure.UNKNOWN)) {
            calls.clear()
            assertEquals<Extraction>(failure, resolver { failure }.resolve(video, 720))
            assertEquals(listOf(first), calls)
        }
    }

    @Test
    fun cancellationDiscardsLateResultsAndPreventsFallback() = runBlocking {
        for (late in listOf(Failure.NO_STREAM, source(first))) {
            calls.clear()
            var published: Extraction? = null
            val job = launch {
                published = resolver {
                    currentCoroutineContext().cancel()
                    late
                }.resolve(video, 720)
            }
            job.join()
            assertTrue(job.isCancelled)
            assertNull(published)
            assertEquals(listOf(first), calls)
        }
    }

    @Test
    fun invalidInputNeverCallsExtractor() = runBlocking {
        val unused = VideoExtractor { _, _, _ -> fail("Unexpected extraction") }
        assertFailsWith<IllegalArgumentException> { OrderedPlaybackResolver(unused, emptyList()) }
        assertFailsWith<IllegalArgumentException> { resolver { source(it) }.resolve(video, 0) }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun retriesNetworkOnceOnTheSameProfileThenAdvancesWhileOnline() = runBlocking {
        val r = OrderedPlaybackResolver(VideoExtractor { _, profile, _ ->
            calls += profile
            Failure.NETWORK
        }, listOf(first, backup), retryNetwork = { true })
        assertEquals<Extraction>(Failure.NETWORK, r.resolve(video, 720))
        assertEquals(listOf(first, first, backup), calls)
    }

    // A failed visitor lookup or a 5xx from one client must not hide the remaining profiles.
    @Test
    fun profileSpecificNetworkFailureFallsBackWhenTheConnectionIsReady() = runBlocking {
        var checks = 0
        val r = OrderedPlaybackResolver(VideoExtractor { _, profile, _ ->
            calls += profile
            if (profile == first) Failure.NETWORK else source(profile)
        }, listOf(first, backup), retryNetwork = { checks++; true })
        assertEquals(backup, assertIs<Extraction.Direct>(r.resolve(video, 720)).profile)
        assertEquals(listOf(first, first, backup), calls)
        assertEquals(2, checks)
    }

    @Test
    fun networkFailureStopsWhenTheConnectionIsLost() = runBlocking {
        var online = true
        val r = OrderedPlaybackResolver(VideoExtractor { _, profile, _ ->
            calls += profile
            Failure.NETWORK
        }, listOf(first, backup), retryNetwork = { online.also { online = false } })
        assertEquals<Extraction>(Failure.NETWORK, r.resolve(video, 720))
        assertEquals(listOf(first, first), calls)
    }

    @Test
    fun refreshMayFallThroughAndReportsOnlyProfileOutcomeAndDuration() = runBlocking {
        val outcomes = mutableListOf<Pair<ProfileId, Failure?>>()
        val resolver = OrderedPlaybackResolver(VideoExtractor { _, p, _ ->
            if (p == first) Failure.NO_STREAM else source(p)
        }, listOf(first, backup)) { p, failure, elapsed ->
            assertTrue(elapsed >= 0)
            outcomes += p to failure
        }
        resolver.resolve(video, 720, first)
        assertEquals(listOf(first to Failure.NO_STREAM, backup to null), outcomes)
    }

    // A deleted or private video answers the same on every client. Ask three profiles, which
    // always span two clients because SABR stays last, instead of all six.
    @Test
    fun unavailableVideoStopsAfterThreeProfilesAgree() = runBlocking {
        val profiles = (1..6).map { ProfileId("p$it") }
        val extractor = VideoExtractor { _, profile, _ ->
            calls += profile
            if (profile == profiles[1]) Failure.NO_STREAM else Failure.UNAVAILABLE
        }
        val result = OrderedPlaybackResolver(extractor, profiles).resolve(video, 720)
        assertEquals<Extraction>(Failure.UNAVAILABLE, result)
        assertEquals(profiles.take(4), calls)
    }
}
