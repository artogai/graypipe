package io.github.artogai.graypipe

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which rendition of an HLS video Media3 itself chooses. */
@UnstableApi
class QualityLimitTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val decoder = object : RendererCapabilities {
        override fun getName() = "test"
        override fun getTrackType() = C.TRACK_TYPE_VIDEO
        override fun supportsFormat(format: Format) = RendererCapabilities.create(C.FORMAT_HANDLED)
        override fun supportsMixedMimeTypeAdaptation() = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
    }

    private fun chosen(sizes: List<Pair<Int, Int>>, height: Int?, autoHeight: Int, vertical: Boolean): Pair<Int, Int>? {
        val formats = sizes.map { (width, tall) ->
            Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VP9).setWidth(width).setHeight(tall)
                .setAverageBitrate(width * tall).build()
        }
        val selector = DefaultTrackSelector(context,
            DefaultTrackSelector(context).parameters.withQuality(height, autoHeight, vertical))
        selector.init({}, DefaultBandwidthMeter.Builder(context).build())
        val result = selector.selectTracks(arrayOf(decoder), TrackGroupArray(TrackGroup(*formats.toTypedArray())),
            MediaSource.MediaPeriodId(Any()), Timeline.EMPTY)
        return result.selections[0]?.let { it.getFormat(0).width to it.getFormat(0).height }
    }

    @Test fun qualityAboveTheScreenPlays() {
        val upright = listOf(720 to 1280, 1080 to 1920, 1440 to 2560, 2160 to 3840)
        val wide = upright.map { (short, long) -> long to short }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            upright.forEach { assertEquals(it, chosen(upright, it.second, 1080, true)) }
            wide.forEach { assertEquals(it, chosen(wide, it.second, 1080, false)) }
            assertEquals("Auto follows its setting", 1440 to 2560, chosen(upright, null, 1440, true))
            assertEquals("Auto follows its setting", 1920 to 1080, chosen(wide, null, 1080, false))
        }
    }
}
