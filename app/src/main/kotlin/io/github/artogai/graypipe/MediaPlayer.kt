package io.github.artogai.graypipe

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.*
import io.github.artogai.graypipe.core.Extraction

@UnstableApi
internal fun Throwable.httpStatus(): Int? = generateSequence(this) { it.cause }
    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
    .firstOrNull()?.responseCode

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
internal fun createPlayer(context: Context, source: Extraction.Source, maxHeight: Int): ExoPlayer {
    val http = DefaultHttpDataSource.Factory()
        .setDefaultRequestProperties(source.headers.filterKeys {
            !it.equals("Range", true) && !it.equals("Accept-Encoding", true)
        })
    val media = when (source) {
        is Extraction.Direct -> {
            fun track(url: String, bytes: Long?) = ProgressiveMediaSource.Factory(
                DataSource.Factory {
                    val upstream = http.createDataSource()
                    if (bytes != null && bytes > 0) RangeDataSource(upstream, bytes) else upstream
                },
            ).setLoadErrorHandlingPolicy(MediaLoadPolicy).createMediaSource(MediaItem.fromUri(url))

            MergingMediaSource(track(source.videoUrl, source.videoBytes), track(source.audioUrl, source.audioBytes))
        }
        is Extraction.Hls -> HlsMediaSource.Factory(http)
            .setLoadErrorHandlingPolicy(MediaLoadPolicy)
            .createMediaSource(MediaItem.fromUri(source.manifestUrl))
    }
    return ExoPlayer.Builder(context).build().apply {
        setAudioAttributes(AudioAttributes.DEFAULT, true)
        setHandleAudioBecomingNoisy(true)
        trackSelectionParameters = trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, maxHeight)
            .build()
        setMediaSource(media)
    }
}
