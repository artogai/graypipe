package io.github.artogai.graypipe.core

import java.io.IOException
import kotlinx.coroutines.flow.Flow

/** A new collection starts a session at a media time. The clock is safe on any thread. */
fun interface SegmentTrack {
    fun segments(startMs: Long, positionMs: () -> Long): Flow<MediaSegment>
}

class MediaSegment(val bytes: ByteArray, val startMs: Long?, val durationMs: Long?) {
    val initialization get() = startMs == null
}

class SegmentFailure(val problem: PlaybackProblem) : IOException(problem.name)
