package io.github.artogai.graypipe.core

import io.github.artogai.graypipe.core.Extraction.Failure
import kotlin.time.Clock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

interface PlaybackResolver {
    fun canRecover(source: Extraction.Source, httpStatus: Int?, stalled: Boolean = false): Boolean
    suspend fun resolve(videoId: VideoId, maxHeight: Int, after: ProfileId? = null): Extraction
}

class OrderedPlaybackResolver(
    private val extractor: VideoExtractor,
    profiles: List<ProfileId>,
) : PlaybackResolver {
    private val candidates = profiles.distinct().also { require(it.isNotEmpty()) }

    override fun canRecover(source: Extraction.Source, httpStatus: Int?, stalled: Boolean): Boolean {
        if (httpStatus == 429 || candidates.indexOf(source.profile) !in 0 until candidates.lastIndex) return false
        return stalled || httpStatus == 403 || source.expiresAt?.let { it <= Clock.System.now() } == true
    }

    override suspend fun resolve(videoId: VideoId, maxHeight: Int, after: ProfileId?): Extraction {
        require(maxHeight > 0)
        val context = currentCoroutineContext()
        context.ensureActive()
        val remaining = if (after == null) candidates else candidates.dropWhile { it != after }.drop(1)
        var last = Failure.NO_STREAM
        for (profile in remaining) {
            context.ensureActive()
            val result = extractor.extract(videoId, profile, maxHeight)
            context.ensureActive()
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
