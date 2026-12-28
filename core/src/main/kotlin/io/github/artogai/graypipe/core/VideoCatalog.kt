package io.github.artogai.graypipe.core

/** Shared session for discovery, playback and metadata. Consumers can depend on a single provider. */
interface VideoCatalog : VideoExtractor, WatchInfoProvider, AudioTrackProvider, CaptionProvider, StoryboardProvider,
    DownloadProvider {
    val search: SearchProvider
    val comments: CommentProvider
    val subscriptions: ChannelSource
    /** Loads ahead what the first video of a launch needs. Failures are not reported: that video loads it itself. */
    suspend fun prewarm()
    suspend fun invalidateDetails(videoId: VideoId)
    suspend fun discardIdleConnections()
    fun pauseForRateLimit(retryAfter: String?)
}
