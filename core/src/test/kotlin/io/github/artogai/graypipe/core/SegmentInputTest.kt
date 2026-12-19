package io.github.artogai.graypipe.core

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class SegmentInputTest {
    private val header = MediaSegment(byteArrayOf(1, 2), null, null)
    private val media = MediaSegment(byteArrayOf(3, 4, 5), 0L, 5000L)
    private val track = SegmentTrack { _, _ -> flowOf(header, media) }

    @Test
    fun readsPartialBuffersAndEndOfStream() {
        SegmentInput(track, 0) { 0 }.use {
            val buffer = ByteArray(5)
            assertEquals(0, it.read(buffer, 0, 0))
            assertEquals(2, it.read(buffer, 0, 5))
            assertEquals(1, it.read(buffer, 2, 1))
            assertEquals(2, it.read(buffer, 3, 2))
            assertEquals(-1, it.read(buffer, 0, 5))
            assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), buffer)
        }
    }

    @Test
    fun seekKeepsTheExistingHeaderAndPropagatesSessionErrors() {
        val failing = SegmentTrack { start, clock ->
            flow {
                check(start == 3500L && clock() == start)
                emit(header)
                emit(media)
                throw SegmentFailure(PlaybackProblem.RATE_LIMIT)
            }
        }
        SegmentInput(failing, 3500) { 0 }.use {
            val buffer = ByteArray(3)
            assertEquals(3, it.read(buffer, 0, 3))
            assertContentEquals(media.bytes, buffer)
            val failure = assertFailsWith<SegmentFailure> { it.read(buffer, 0, 3) }
            assertEquals(PlaybackProblem.RATE_LIMIT, failure.problem)
        }
    }

    @Test
    fun closingCancelsBlockedProducerAndUnblocksReader() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val hanging = SegmentTrack { _, _ ->
            flow {
                started.complete(Unit)
                try { awaitCancellation() } finally { done.complete(Unit) }
            }
        }
        val input = SegmentInput(hanging, 0) { 0 }
        val reader = async(Dispatchers.IO) { input.read(ByteArray(2), 0, 2) }
        withTimeout(3000) {
            started.await()
            input.close()
            input.close()
            done.await()
            assertEquals(-1, reader.await())
        }
    }
}
