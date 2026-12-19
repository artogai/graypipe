@file:OptIn(com.metrolist.innertubex.sabr.ExperimentalSabrApi::class)

package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.sabr.SabrFailureKind
import com.metrolist.innertubex.sabr.SabrProtocolException
import io.github.artogai.graypipe.core.PlaybackProblem
import io.github.artogai.graypipe.core.SegmentFailure
import java.io.IOException
import kotlin.test.*

class SabrTest {
    @Test
    fun sessionFailuresPreserveStopAndReloadSignals() {
        fun problem(kind: SabrFailureKind, status: Int? = null) =
            segmentProblem(IOException(SabrProtocolException("private", kind, status)))
        assertEquals(PlaybackProblem.ATTESTATION, problem(SabrFailureKind.ATTESTATION_REQUIRED))
        assertEquals(PlaybackProblem.ACCESS, problem(SabrFailureKind.RELOAD_PLAYER))
        assertEquals(PlaybackProblem.RATE_LIMIT, problem(SabrFailureKind.RELOAD_PLAYER, 429))
        assertEquals(PlaybackProblem.SERVER, problem(SabrFailureKind.PROTOCOL, 503))
        assertEquals(PlaybackProblem.CONNECTION, segmentProblem(IOException("private")))
        val limited = IOException(SegmentFailure(PlaybackProblem.RATE_LIMIT))
        assertEquals(PlaybackProblem.RATE_LIMIT, segmentProblem(limited))
    }

    @Test
    fun sabrIsTheLastCandidate() {
        assertEquals(YouTubeExtractor.visionSabr, YouTubeExtractor.playbackProfiles.last())
    }
}
