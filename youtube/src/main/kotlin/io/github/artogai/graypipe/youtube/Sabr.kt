@file:OptIn(com.metrolist.innertubex.sabr.ExperimentalSabrApi::class)

package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.sabr.*
import io.github.artogai.graypipe.core.*
import io.ktor.client.HttpClient
import java.io.IOException
import kotlinx.coroutines.flow.*

internal fun ExtractedStream.toSegmented(id: VideoId, client: HttpClient): Extraction {
    if (profileId != YouTubeExtractor.specs.getValue(YouTubeExtractor.visionSabr).libraryProfile) {
        return Extraction.Failure.PROFILE_MISMATCH
    }
    val video = sabrVideoBootstrap ?: return Extraction.Failure.NO_STREAM
    val audio = sabrBootstrap ?: return Extraction.Failure.NO_STREAM
    val height = videoHeight ?: return Extraction.Failure.NO_STREAM
    if (videoId != id.value || video.videoId != videoId || audio.videoId != videoId ||
        video.durationMs <= 0 || audio.durationMs <= 0 || height <= 0
    ) return Extraction.Failure.NO_STREAM
    return Extraction.Segmented(
        id, YouTubeExtractor.visionSabr, track(client, video, true), track(client, audio, false),
        maxOf(video.durationMs, audio.durationMs), height, availableVideoHeights.toList(),
        expiresAt, mediaMetadata?.title, mediaMetadata?.author, videoWidth,
    )
}

private fun track(client: HttpClient, bootstrap: SabrBootstrap, video: Boolean) = SegmentTrack { start, clock ->
    flow {
        val chunks = if (video) {
            SabrVideoStream(client, bootstrap, initialPlayerTimeMs = start, playbackPositionMs = clock).chunks()
        } else {
            SabrAudioStream(client, bootstrap, initialPlayerTimeMs = start, playbackPositionMs = clock).chunks()
        }
        var end = 0L
        chunks.collect { chunk ->
            if (chunk.data.isEmpty()) return@collect
            if (chunk.isInitialization) {
                emit(MediaSegment(chunk.data, null, null))
            } else {
                val time = chunk.startMs ?: throw SegmentFailure(PlaybackProblem.FORMAT)
                val duration = chunk.durationMs ?: throw SegmentFailure(PlaybackProblem.FORMAT)
                if (duration <= 0) throw SegmentFailure(PlaybackProblem.FORMAT)
                end = time + duration
                emit(MediaSegment(chunk.data, time, duration))
            }
        }
        if (end + 1000 < bootstrap.durationMs) throw SegmentFailure(PlaybackProblem.STALLED)
    }.catch { cause ->
        throw SegmentFailure(segmentProblem(cause))
    }
}

internal fun segmentProblem(cause: Throwable): PlaybackProblem {
    val causes = generateSequence(cause) { it.cause }
    if (causes.any { it is ApiRateLimit }) return PlaybackProblem.RATE_LIMIT
    causes.filterIsInstance<SegmentFailure>().firstOrNull()?.let { return it.problem }
    val protocol = causes.filterIsInstance<SabrProtocolException>().firstOrNull()
    if (protocol != null) {
        if (protocol.httpStatusCode == 429) return PlaybackProblem.RATE_LIMIT
        return when (protocol.kind) {
            SabrFailureKind.ATTESTATION_REQUIRED -> PlaybackProblem.ATTESTATION
            SabrFailureKind.RELOAD_PLAYER -> PlaybackProblem.ACCESS
            else -> classifyHttp(protocol.httpStatusCode) ?: PlaybackProblem.FORMAT
        }
    }
    return if (cause is IOException) PlaybackProblem.CONNECTION else PlaybackProblem.OTHER
}
