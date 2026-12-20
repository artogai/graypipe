package io.github.artogai.graypipe.core

/** Deterministic cross-screen data. The caller supplies transport and media, never this fixture. */
class OfflineCatalog(private val mediaUrl: String, private val now: Long = System.currentTimeMillis()) : VideoCatalog, SearchProvider {
    val channel = Channel("UC0000000000000000000000", "Orbit Lab")
    val videos = (1..24).map { index ->
        SearchVideo(VideoId("orbit" + index.toString().padStart(6, '0')), "Orbit lesson $index", null,
            channel.title, channel, "0:20", false, "100 views")
    }

    override val search get() = this
    override val subscriptions = ChannelSource { subscription, _ ->
        require(subscription.channel.id == channel.id)
        ChannelUpdate(channel, videos.mapIndexed { i, video ->
            Publication(video, now - (i + 1) * DAY)
        }, true)
    }

    override suspend fun suggestions(query: String) =
        listOf("orbit", "orbit lesson").filter { it.startsWith(query.trim(), ignoreCase = true) }

    override suspend fun page(feed: Feed, continuation: String?): SearchPage {
        val rows = when (feed) {
            is Feed.Uploads -> videos.filter { it.channel?.id == feed.channel.id }
            is Feed.Query -> buildList<SearchItem> {
                if (feed.filter != SearchFilter.VIDEOS) add(channel)
                if (feed.filter != SearchFilter.CHANNELS) addAll(videos)
            }.filter { it.title.contains(feed.text, ignoreCase = true) }
        }
        val start = continuation?.toInt() ?: 0
        val end = minOf(start + 12, rows.size)
        return SearchPage(rows.subList(start, end), end.takeIf { it < rows.size }?.toString())
    }

    override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
        val video = videos.first { it.id == videoId }
        return Extraction.Combined(videoId, profile, mediaUrl, emptyMap(), null, null, video.title, video.author)
    }

    override suspend fun watchInfo(videoId: VideoId) = WatchInfo(
        listOf(Chapter(0, "Launch"), Chapter(10_000, "Orbit")), channel, "Local flight notes",
        "100 views", "1 day ago", "100 views", "Jan 1, 2026", videos.filter { it.id != videoId }.take(4),
    )

    override suspend fun captions(videoId: VideoId) =
        listOf(CaptionTrack("en", "English", false) { listOf(Caption(0, 19_000, "Liftoff")) })
    override suspend fun audioTracks(videoId: VideoId) = listOf("English", "Spanish").map { language ->
        AudioTrack(language, language, mediaUrl, null, emptyMap(), kotlin.time.Instant.DISTANT_FUTURE)
    }
    override suspend fun storyboard(videoId: VideoId): Storyboard? = null
    override suspend fun invalidateDetails(videoId: VideoId) = Unit
    override suspend fun discardIdleConnections() = Unit
    override fun pauseForRateLimit(retryAfter: String?) = Unit
}
