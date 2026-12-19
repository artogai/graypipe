package io.github.artogai.graypipe.core

import io.github.artogai.graypipe.core.Extraction.Failure
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

interface PlaybackResolver {
    fun recoveryProfile(
        source: Extraction.Source, httpStatus: Int?, refreshed: ProfileId? = null, stalled: Boolean = false,
    ): ProfileId?
    suspend fun resolve(videoId: VideoId, maxHeight: Int, startAt: ProfileId? = null): Extraction
}

class OrderedPlaybackResolver(
    private val extractor: VideoExtractor,
    profiles: List<ProfileId>,
    private val report: (ProfileId, Failure?, Long) -> Unit = { _, _, _ -> },
) : PlaybackResolver {
    private val candidates = profiles.distinct().also { require(it.isNotEmpty()) }

    override fun recoveryProfile(
        source: Extraction.Source, httpStatus: Int?, refreshed: ProfileId?, stalled: Boolean,
    ): ProfileId? {
        val index = candidates.indexOf(source.profile)
        if (index < 0 || httpStatus == 429) return null
        val expired = source.expiresAt?.let { it <= Clock.System.now() } == true
        // A fresh URL can recover a 403 even if no other profile serves this video.
        if (httpStatus == 403 || expired) {
            if (refreshed != source.profile) return source.profile
        } else if (!stalled) return null
        return candidates.getOrNull(index + 1)
    }

    override suspend fun resolve(videoId: VideoId, maxHeight: Int, startAt: ProfileId?): Extraction {
        require(maxHeight > 0)
        val context = currentCoroutineContext()
        context.ensureActive()
        val remaining = if (startAt == null) candidates else candidates.dropWhile { it != startAt }
        var last = Failure.NO_STREAM
        for (profile in remaining) {
            context.ensureActive()
            val started = TimeSource.Monotonic.markNow()
            val result = extractor.extract(videoId, profile, maxHeight)
            context.ensureActive()
            report(profile, result as? Failure, started.elapsedNow().inWholeMilliseconds)
            when (result) {
                is Extraction.Source -> return result
                is Failure -> {
                    if (!result.tryNextProfile()) return result
                    last = result
                }
            }
        }
        return last
    }

    private fun Failure.tryNextProfile() = when (this) {
        Failure.UNSUPPORTED_PROFILE, Failure.PROFILE_MISMATCH, Failure.NO_STREAM -> true
        Failure.RESTRICTED, Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNKNOWN -> false
    }
}
