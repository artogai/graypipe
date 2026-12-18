package io.github.artogai.graypipe

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException

/** Expose one seekable file to Media3 while reading it in bounded HTTP ranges. */
@UnstableApi
internal class RangeDataSource(
    private val upstream: DataSource,
    private val fileSize: Long,
) : DataSource by upstream {
    private lateinit var request: DataSpec
    private var offset = 0L
    private var remaining = 0L
    private var inRange = 0L

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        offset = 0
        remaining = fileSize - dataSpec.position
        if (remaining < 0) throw EOFException("Position beyond media length")
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
        if (remaining > 0) openRange()
        return remaining
    }

    private fun openRange() {
        inRange = minOf(remaining, 1024L * 1024)
        upstream.open(request.subrange(offset, inRange))
    }

    override fun read(buffer: ByteArray, bufferOffset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (inRange == 0L) {
            upstream.close()
            openRange()
        }
        val count = upstream.read(buffer, bufferOffset, minOf(length, inRange.toInt()))
        if (count == C.RESULT_END_OF_INPUT) throw EOFException("Incomplete media range")
        offset += count
        remaining -= count
        inRange -= count
        return count
    }
}
