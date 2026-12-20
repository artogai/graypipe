package io.github.artogai.graypipe.core

import io.github.artogai.graypipe.core.Extraction.Failure
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

interface PlaybackResolver {
    suspend fun resolve(videoId: VideoId, maxHeight: Int, startAt: ProfileId? = null): Extraction
}

class OrderedPlaybackResolver(
    private val extractor: VideoExtractor,
    profiles: List<ProfileId>,
    private val retryNetwork: suspend () -> Boolean = { false },
    private val report: (ProfileId, Failure?, Long) -> Unit = { _, _, _ -> },
) : PlaybackResolver {
    private val candidates = profiles.distinct().also { require(it.isNotEmpty()) }

    override suspend fun resolve(videoId: VideoId, maxHeight: Int, startAt: ProfileId?): Extraction {
        require(maxHeight > 0)
        val context = currentCoroutineContext()
        context.ensureActive()
        val remaining = if (startAt == null) candidates else candidates.dropWhile { it != startAt }
        var last = Failure.NO_STREAM
        var retried = false
        var unavailable = 0
        for (profile in remaining) {
            while (true) {
                context.ensureActive()
                val started = TimeSource.Monotonic.markNow()
                val result = extractor.extract(videoId, profile, maxHeight)
                context.ensureActive()
                report(profile, result as? Failure, started.elapsedNow().inWholeMilliseconds)
                when (result) {
                    is Extraction.Source -> return result
                    is Failure -> {
                        if (result == Failure.NETWORK) {
                            // Offline: every profile would fail the same way.
                            if (!retryNetwork()) return result
                            if (!retried) {
                                retried = true
                                continue
                            }
                            // Online and still failing: a server or client-specific problem.
                            last = result
                            break
                        }
                        if (!result.tryNextProfile()) return result
                        // Three agreeing profiles span two clients, since SABR is always last.
                        if (result == Failure.UNAVAILABLE && ++unavailable >= 3) return result
                        last = result
                        break
                    }
                }
            }
        }
        return last
    }
}

fun Failure.tryNextProfile() = when (this) {
    Failure.UNSUPPORTED_PROFILE, Failure.PROFILE_MISMATCH, Failure.NO_STREAM, Failure.UNAVAILABLE -> true
    Failure.RESTRICTED, Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNKNOWN -> false
}
