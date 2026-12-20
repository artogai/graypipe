package io.github.artogai.graypipe.core

/** Shared session for discovery, playback and metadata. Consumers can depend on a single provider. */
interface VideoCatalog : VideoExtractor, WatchInfoProvider, AudioTrackProvider, CaptionProvider, StoryboardProvider {
    val search: SearchProvider
    val comments: CommentProvider
    val subscriptions: ChannelSource
    suspend fun invalidateDetails(videoId: VideoId)
    suspend fun discardIdleConnections()
    fun pauseForRateLimit(retryAfter: String?)
}
