package io.github.artogai.graypipe

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import io.github.artogai.graypipe.core.Diagnostics
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import io.github.artogai.graypipe.core.AudioRendition
import io.github.artogai.graypipe.core.longSide
import io.github.artogai.graypipe.core.preferredRendition
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.*
import io.github.artogai.graypipe.core.AudioTrack
import io.github.artogai.graypipe.core.Extraction

@UnstableApi
internal fun Throwable.httpStatus(): Int? = generateSequence(this) { it.cause }
    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
    .firstOrNull()?.responseCode

@UnstableApi
internal fun Throwable.retryAfter(): String? = generateSequence(this) { it.cause }
    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
    .firstOrNull()?.headerFields?.entries?.firstOrNull { it.key.equals("Retry-After", true) }
    ?.value?.firstOrNull()

// Pass access failures to the resolver without retrying the same signed URL.
@UnstableApi
private object MediaLoadPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
        when (loadErrorInfo.exception.httpStatus()) {
            403, 429 -> C.TIME_UNSET
            else -> super.getRetryDelayMsFor(loadErrorInfo)
        }

    override fun getFallbackSelectionFor(
        fallbackOptions: FallbackOptions,
        loadErrorInfo: LoadErrorInfo,
    ): FallbackSelection? = when (loadErrorInfo.exception.httpStatus()) {
        403, 429 -> null
        else -> super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)
    }
}

@UnstableApi
internal fun createPlayer(context: Context, source: Extraction.Source, audio: AudioTrack?, clock: () -> Long): ExoPlayer {
    return ExoPlayer.Builder(context)
        // Keep 20 seconds behind the playhead so a double-tap back does not download again.
        .setLoadControl(DefaultLoadControl.Builder().setBackBuffer(20_000, true).build())
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setMediaSource(playbackMedia(context, source, audio, clock))
            addAnalyticsListener(DecoderLog)
        }
}

// Hardware decoders on Qualcomm start with "c2.qti". "c2.android" means software decoding.
@UnstableApi
private object DecoderLog : AnalyticsListener {
    override fun onVideoDecoderInitialized(time: AnalyticsListener.EventTime, name: String, initializedMs: Long, durationMs: Long) =
        Diagnostics.info("playback", "decoder video=$name initMs=$durationMs")

    override fun onAudioDecoderInitialized(time: AnalyticsListener.EventTime, name: String, initializedMs: Long, durationMs: Long) =
        Diagnostics.info("playback", "decoder audio=$name initMs=$durationMs")

    override fun onVideoInputFormatChanged(time: AnalyticsListener.EventTime, format: Format, evaluation: DecoderReuseEvaluation?) =
        Diagnostics.info("playback", "format video=${format.codecs ?: format.sampleMimeType} ${format.width}x${format.height} " +
            "fps=${format.frameRate} bitrate=${format.bitrate}")

    override fun onDroppedVideoFrames(time: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
        Diagnostics.info("playback", "droppedFrames=$droppedFrames inMs=$elapsedMs")
}

@UnstableApi
internal fun playbackMedia(context: Context, source: Extraction.Source, audio: AudioTrack?, clock: () -> Long): androidx.media3.exoplayer.source.MediaSource {
    fun item(url: String) = MediaItem.Builder()
        .setUri(url)
        .setMediaId(source.videoId.value)
        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
            .setTitle(source.title)
            .setArtist(source.author)
            .build())
        .build()

    fun http(headers: Map<String, String>) = DefaultHttpDataSource.Factory()
        .setDefaultRequestProperties(headers.filterKeys {
            !it.equals("Range", true) && !it.equals("Accept-Encoding", true)
        })

    fun track(url: String, bytes: Long?, headers: Map<String, String>) = ProgressiveMediaSource.Factory(
        DataSource.Factory {
            progressiveDataSource(context, http(headers), bytes)
        },
    ).setLoadErrorHandlingPolicy(MediaLoadPolicy).createMediaSource(item(url))

    val alternate = audio?.let { track(it.url, it.bytes, it.headers) }
    return when (source) {
        is Extraction.Direct -> MergingMediaSource(
            track(source.videoUrl, source.videoBytes, source.headers),
            alternate ?: track(source.audioUrl, source.audioBytes, source.headers),
        )
        is Extraction.Segmented -> MergingMediaSource(
            segmentMedia(item("graypipe://session/video"), source.video, source.durationMs, clock),
            alternate ?: segmentMedia(item("graypipe://session/audio"), source.audio, source.durationMs, clock),
        )
        is Extraction.Combined -> {
            val combined = track(source.url, source.bytes, source.headers)
            if (alternate == null) combined
            else MergingMediaSource(FilteringMediaSource(combined, C.TRACK_TYPE_VIDEO), alternate)
        }
        is Extraction.Hls -> {
            val hls = HlsMediaSource.Factory(http(source.headers))
                .setLoadErrorHandlingPolicy(MediaLoadPolicy)
                .createMediaSource(item(source.manifestUrl))
            if (alternate == null) hls
            else MergingMediaSource(FilteringMediaSource(hls, C.TRACK_TYPE_VIDEO), alternate)
        }
    }
}

/** [height] is a choice from the menu and exact. Without one, Auto keeps the short side within [autoHeight]. */
@UnstableApi
internal fun TrackSelectionParameters.withQuality(height: Int?, autoHeight: Int, vertical: Boolean): TrackSelectionParameters {
    val upright = vertical && height == null
    return buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        .setPreferredAudioLanguages()
        // Media3 prefers renditions within the screen size to the ones asked for.
        .clearViewportSizeConstraints()
        .setMinVideoSize(0, height ?: 0)
        .setMaxVideoSize(
            // A widescreen video is lower than its quality says, so Auto limits both sides.
            if (upright) autoHeight else if (height == null) longSide(autoHeight) else Int.MAX_VALUE,
            if (upright) Int.MAX_VALUE else height ?: autoHeight,
        )
        .build()
}

// Avoid Media3's device-language tie breaker when a manifest contains several audio groups.
@UnstableApi
internal fun ExoPlayer.preferOriginalAudio(tracks: androidx.media3.common.Tracks) {
    val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
    if (groups.sumOf { it.length } < 2) return
    val candidates = groups.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it }
    }
    val index = preferredRendition(candidates.map { (group, i) ->
        val format = group.getTrackFormat(i)
        AudioRendition(
            original = format.label?.contains(Regex("""\boriginal\b""", RegexOption.IGNORE_CASE)) == true,
            dubbed = format.roleFlags and C.ROLE_FLAG_DUB != 0,
            main = format.roleFlags and C.ROLE_FLAG_MAIN != 0,
            default = format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
        )
    }) ?: return
    val (group, i) = candidates[index]
    val selection = TrackSelectionOverride(group.mediaTrackGroup, i)
    if (trackSelectionParameters.overrides[group.mediaTrackGroup] == selection) return
    trackSelectionParameters = trackSelectionParameters.buildUpon().setOverrideForType(selection).build()
}
