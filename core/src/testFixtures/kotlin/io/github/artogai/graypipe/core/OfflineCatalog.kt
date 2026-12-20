package io.github.artogai.graypipe.core

/** Deterministic cross-screen data. The caller supplies transport and media, never this fixture. */
class OfflineCatalog(
    private val mediaUrl: String, private val now: Long = System.currentTimeMillis(),
    private val onBrowse: (Feed.Uploads) -> Unit = {},
) : VideoCatalog, SearchProvider {
    val channel = Channel("UC0000000000000000000000", "Orbit Lab")
    val radio = Channel("UC0000000000000000000001", "Radio Lab")
    val videos = (1..24).map { index ->
        SearchVideo(VideoId("orbit" + index.toString().padStart(6, '0')), "Orbit lesson $index", null,
            channel.title, channel, "0:20", false, "100 views")
    }

    private val streams = listOf(
        videos.first().copy(id = VideoId("orbitlive01"), title = "Mission control", live = true, duration = null),
        videos.first().copy(id = VideoId("orbitlive02"), title = "Launch replay"),
    )
    private val shorts = listOf(videos.first().copy(id = VideoId("orbitclip01"), title = "Quick launch", duration = null))
    private val broadcast = streams.first().copy(id = VideoId("radiolive01"), title = "Radio broadcast",
        channel = radio, author = radio.title)
    private val soon = broadcast.copy(id = VideoId("radiosoon01"), title = "Next broadcast", live = false, upcoming = true)
    private val playable = videos + streams + shorts + broadcast

    override val search get() = this
    override val subscriptions = ChannelSource { subscription, _ ->
        val uploads = if (subscription.channel.id == radio.id) listOf(broadcast) else videos
        ChannelUpdate(subscription.channel, uploads.mapIndexed { i, video ->
            Publication(video, now - (i + 1) * DAY)
        }, true)
    }

    override suspend fun suggestions(query: String) =
        listOf("orbit", "orbit lesson").filter { it.startsWith(query.trim(), ignoreCase = true) }

    override suspend fun page(feed: Feed, continuation: String?): SearchPage {
        val rows = when (feed) {
            is Feed.Uploads -> {
                val tab = feed.tab ?: if (feed.channel.id == radio.id) ChannelTab.LIVE else ChannelTab.VIDEOS
                onBrowse(feed.copy(tab = tab))
                when (tab) {
                    ChannelTab.VIDEOS -> videos
                    ChannelTab.LIVE -> streams + broadcast + soon
                    ChannelTab.SHORTS -> shorts
                }.filter { it.channel?.id == feed.channel.id }
            }
            is Feed.Query -> buildList<SearchItem> {
                if (feed.filter != SearchFilter.VIDEOS) addAll(listOf(channel, radio))
                if (feed.filter != SearchFilter.CHANNELS) addAll(videos)
            }.filter { it.title.contains(feed.text, ignoreCase = true) }
        }
        val start = continuation?.toInt() ?: 0
        val end = minOf(start + 12, rows.size)
        val tabs = if (feed !is Feed.Uploads || continuation != null) null
            else if (feed.channel.id == radio.id) listOf(ChannelTab.LIVE) else ChannelTab.entries
        return SearchPage(rows.subList(start, end), end.takeIf { it < rows.size }?.toString(), channelTabs = tabs)
    }

    override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
        if (videoId == soon.id) return Extraction.Failure.UPCOMING
        val video = playable.first { it.id == videoId }
        return Extraction.Combined(videoId, profile, mediaUrl, emptyMap(), null, null, video.title, video.author)
    }

    override suspend fun watchInfo(videoId: VideoId) = WatchInfo(
        listOf(Chapter(0, "Launch"), Chapter(10_000, "Orbit")), playable.first { it.id == videoId }.channel, "Local flight notes",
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
