@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.artogai.graypipe

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.extractor.*
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import io.github.artogai.graypipe.core.*

/** Positions in this private source are seek times in ms, never network byte ranges. */
internal fun segmentMedia(
    item: MediaItem, track: SegmentTrack, durationMs: Long, positionMs: () -> Long,
): ProgressiveMediaSource {
    val data = DataSource.Factory { SegmentDataSource(track, positionMs) }
    val formats = ExtractorsFactory {
        arrayOf(
            TimedExtractor(MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES), durationMs),
            TimedExtractor(FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED), durationMs),
        )
    }
    // A native retry would reopen at a byte offset. Re-extract through the service instead.
    return ProgressiveMediaSource.Factory(data, formats)
        .setContinueLoadingCheckIntervalBytes(32 * 1024)
        .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(0) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo) = C.TIME_UNSET
        })
        .createMediaSource(item)
}

private class TimedExtractor(extractor: Extractor, private val durationMs: Long) : ForwardingExtractor(extractor) {
    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                super.seekMap(object : SeekMap {
                    override fun isSeekable() = true
                    override fun getDurationUs() = durationMs * 1000
                    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                        val ms = (timeUs / 1000).coerceIn(0, durationMs - 1)
                        return SeekMap.SeekPoints(SeekPoint(ms * 1000, ms))
                    }
                })
            }
        })
    }
}

private class SegmentDataSource(
    private val track: SegmentTrack,
    private val clock: () -> Long,
) : BaseDataSource(true) {
    private var location: Uri? = null
    private var stream: SegmentInput? = null
    override fun getUri() = location

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        location = dataSpec.uri
        stream = SegmentInput(track, dataSpec.position, clock)
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = checkNotNull(stream).read(buffer, offset, length)
        if (count > 0) bytesTransferred(count)
        return count
    }

    override fun close() {
        val input = stream ?: return
        stream = null
        input.close()
        location = null
        transferEnded()
    }
}
