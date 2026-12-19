package io.github.artogai.graypipe.core

import java.io.Closeable
import java.io.InterruptedIOException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Blocking loader bridge. No queue of downloaded segments while playback is paused. */
class SegmentInput(track: SegmentTrack, startMs: Long, clock: () -> Long) : Closeable {
    private val channel = Channel<ByteArray>(Channel.RENDEZVOUS)
    private var bytes = ByteArray(0)
    private var cursor = 0
    private val producer = CoroutineScope(Dispatchers.IO).launch {
        try {
            track.segments(startMs) { maxOf(clock(), startMs) }.collect { chunk ->
                // The extractor already owns the container header on non-zero seeks.
                if (chunk.bytes.isNotEmpty() && (!chunk.initialization || startMs == 0L)) {
                    channel.send(chunk.bytes)
                }
            }
            channel.close()
        } catch (e: Exception) {
            channel.close(e as? SegmentFailure ?: SegmentFailure(PlaybackProblem.OTHER))
        }
    }

    fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (cursor == bytes.size) {
            val result = try {
                runBlocking { channel.receiveCatching() }
            } catch (_: InterruptedException) {
                close()
                throw InterruptedIOException()
            }
            result.exceptionOrNull()?.let { throw it }
            bytes = result.getOrNull() ?: return -1
            cursor = 0
        }
        val count = minOf(length, bytes.size - cursor)
        bytes.copyInto(target, offset, cursor, cursor + count)
        cursor += count
        return count
    }

    override fun close() {
        channel.close()
        producer.cancel()
    }
}
