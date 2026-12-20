package io.github.artogai.graypipe.core

import io.github.artogai.graypipe.core.PlaybackProblem.*
import kotlin.test.*

class RecoveryTest {
    private val id = VideoId("a1234567890")
    private val first = ProfileId("direct")
    private val last = ProfileId("hls")
    private val profiles = listOf(first, last)
    private val direct = Extraction.Direct(id, first, "v", "a", emptyMap(), 720, listOf(720), null)
    private val hls = Extraction.Hls(id, last, "m", emptyMap(), null, live = true)
    private val budget = RecoveryBudget { 0 }

    private fun plan(
        problem: PlaybackProblem, source: Extraction.Source = direct, refreshed: ProfileId? = null,
        expired: Boolean = false, now: Long = 0, alternateAudio: Boolean = false,
    ) = budget.decide(problem, source, profiles, refreshed, expired, now, alternateAudio)

    // Phone logs: a fresh Direct link got 403 again every time, while HLS played. Direct moves on at once.
    @Test
    fun directAccessFailureMovesOnWithoutARefresh() {
        assertEquals(Recovery.Resolve(last), plan(ACCESS))
        // An expired link, a dub link, or Direct as the last profile still get one refresh.
        assertEquals(Recovery.Resolve(first), plan(ACCESS, expired = true))
        assertEquals(Recovery.Resolve(first), plan(ACCESS, alternateAudio = true))
        assertEquals(Recovery.Resolve(first), budget.decide(ACCESS, direct, listOf(first), null, false, 0))
        assertEquals(Recovery.Stop, budget.decide(ACCESS, direct, listOf(first), first, false, 0))
    }

    @Test
    fun accessRefreshesOtherProfilesOnceAndStops() {
        assertEquals(Recovery.Resolve(last), plan(ACCESS, hls))
        assertEquals(Recovery.Stop, plan(ACCESS, hls, last))
        assertEquals(Recovery.Resolve(first), plan(OTHER, expired = true))
        assertEquals(Recovery.Stop, plan(OTHER))
    }

    @Test
    fun rateLimitsTakePriorityEvenAfterExpiry() {
        assertEquals(Recovery.Stop, plan(ATTESTATION, expired = true))
        assertEquals(RATE_LIMIT, classifyHttp(429))
        assertEquals(Recovery.Stop, plan(RATE_LIMIT, expired = true))
        assertEquals(ACCESS, classifyHttp(403))
        assertEquals(MISSING, classifyHttp(404))
        assertEquals(SERVER, classifyHttp(503))
        assertNull(classifyHttp(401))
        assertNull(classifyHttp(null))
    }

    @Test
    fun waitsOfflineAndBoundsConnectionRetriesWithoutSwitching() {
        repeat(3) { assertEquals(Recovery.WaitForNetwork, plan(OFFLINE)) }
        assertEquals(Recovery.Retry(1000), plan(CONNECTION))
        assertEquals(Recovery.Retry(2000), plan(CONNECTION, now = 5000))
        assertEquals(Recovery.Stop, plan(CONNECTION, now = 124999))
        assertEquals(Recovery.Retry(1000), plan(CONNECTION, now = 125000))
    }

    @Test
    fun serverFailuresCanMoveForwardAfterBackoff() {
        repeat(2) { assertIs<Recovery.Retry>(plan(SERVER)) }
        assertEquals(Recovery.Resolve(last), plan(SERVER))
        assertEquals(Recovery.Stop, plan(SERVER, hls))
    }

    @Test
    fun reloadsStuckPlaylistOnceAndChangesSourceForCodecFailures() {
        for (problem in listOf(STALLED, PLAYLIST)) {
            assertEquals(Recovery.Resolve(last), plan(problem, hls))
            assertEquals(Recovery.Stop, plan(problem, hls, last))
        }
        for (problem in listOf(STALLED, DECODER, FORMAT)) {
            assertEquals(Recovery.Resolve(last), plan(problem))
        }
    }

    // One confirmed access failure is enough: the next videos start on the next profile for ten minutes.
    @Test
    fun oneAccessFailureDemotesForTenMinutes() {
        val history = ProfileHistory()
        history.failed(first, 20)
        assertEquals(listOf(last, first), history.order(profiles, 100))
        assertEquals(profiles, history.order(profiles, 600020))
    }
}
