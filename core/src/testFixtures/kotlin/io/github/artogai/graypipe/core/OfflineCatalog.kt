package io.github.artogai.graypipe.core

/** The description of every video. It links its start, the playlist, itself within the playlist, and a channel. */
const val FLIGHT_NOTES = "Local flight notes. From 0:00, or as a part of the course. Start here. Listen to Radio."

/** Videos that do not open. YouTube explains only the first one. */
val MEMBERS_VIDEO = VideoId("orbitpaid01")
val HIDDEN_VIDEO = VideoId("orbithide01")

/** Deterministic cross-screen data. The caller supplies transport and media, never this fixture. */
class OfflineCatalog(
    private val mediaUrl: String, private val now: Long = System.currentTimeMillis(),
    private val shortUrl: String = mediaUrl, private val onBrowse: (Feed.Uploads) -> Unit = {},
    /** The bytes of every downloaded track. */
    private val track: () -> ByteArray = { ByteArray(1000) },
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
    private val shorts = listOf(videos.first().copy(id = VideoId("orbitclip01"), title = "Quick launch", duration = null, short = true))
    // Starts with the last lesson, so its order differs from the channel's.
    private val playlists = listOf(Playlist("PLorbit000001", "Orbit course", null, channel, "24 videos"),
        Playlist("PLorbit000002", "Members course", null, channel, "3 videos"))
    private val broadcast = streams.first().copy(id = VideoId("radiolive01"), title = "Radio broadcast",
        channel = radio, author = radio.title)
    private val bonus = broadcast.copy(id = MEMBERS_VIDEO, title = "Bonus broadcast", live = false, duration = "0:20", members = true)
    private val soon = broadcast.copy(id = VideoId("radiosoon01"), title = "Next broadcast", live = false, upcoming = true)
    // Enough announcements to fill most of the first Live page, then replays on a second page.
    private val schedule = listOf(soon) + (2..6).map {
        soon.copy(id = VideoId("radiosoon0$it"), title = "Scheduled broadcast $it")
    }
    private val replays = (1..8).map {
        broadcast.copy(id = VideoId("radiorep0$it"), title = "Radio replay $it", live = false, duration = "0:20")
    }
    private val playable = videos + streams + shorts + broadcast + replays

    override val search get() = this
    override val subscriptions = ChannelSource { subscription, _, _ ->
        val uploads = if (subscription.channel.id == radio.id) listOf(broadcast) else videos
        ChannelUpdate(subscription.channel, uploads.mapIndexed { i, video ->
            Publication(video, now - (i + 1) * DAY)
        }, true)
    }

    override suspend fun suggestions(query: String) =
        listOf("orbit", "orbit lesson").filter { it.startsWith(query.trim(), ignoreCase = true) }

    override suspend fun channelId(name: String) = radio.id.takeIf { name == "@radiolab" }

    override suspend fun page(feed: Feed, continuation: String?): SearchPage {
        val rows = when (feed) {
            is Feed.Uploads -> {
                val tab = feed.tab ?: if (feed.channel.id == radio.id) ChannelTab.LIVE else ChannelTab.VIDEOS
                onBrowse(feed.copy(tab = tab))
                when (tab) {
                    ChannelTab.VIDEOS -> videos
                    ChannelTab.LIVE -> streams + broadcast + bonus + schedule + replays
                    ChannelTab.SHORTS -> shorts
                    ChannelTab.PLAYLISTS -> return SearchPage(playlists, null)
                }.filter { it.channel?.id == feed.channel.id }
            }
            is Feed.Contents -> if (feed.playlist.id == playlists.last().id)
                listOf(videos.first(), bonus, bonus.copy(id = VideoId("orbitpaid02"))) else videos.reversed()
            is Feed.Query -> buildList<SearchItem> {
                if (feed.filter != SearchFilter.VIDEOS) addAll(listOf(channel, radio))
                if (feed.filter != SearchFilter.CHANNELS) addAll(videos)
            }.filter { it.title.contains(feed.text, ignoreCase = true) }
        }
        val start = continuation?.toInt() ?: 0
        val end = minOf(start + 12, rows.size)
        val tabs = if (feed !is Feed.Uploads || continuation != null) null
            else if (feed.channel.id == radio.id) listOf(ChannelTab.LIVE) else ChannelTab.entries
        return SearchPage(rows.subList(start, end), end.takeIf { it < rows.size }?.toString(), channelTabs = tabs,
            title = playlists.first().title.takeIf { feed is Feed.Contents && continuation == null },
            owner = listOf(channel, radio).find { it.id == (feed as? Feed.Uploads)?.channel?.id && continuation == null })
    }

    override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
        if (videoId == soon.id) return Extraction.Failure.UPCOMING
        if (videoId == MEMBERS_VIDEO || videoId == HIDDEN_VIDEO) return Extraction.Failure.NO_STREAM
        val video = playable.first { it.id == videoId }
        return Extraction.Combined(videoId, profile, if (video.short) shortUrl else mediaUrl, emptyMap(), null, null, video.title, video.author)
    }

    override fun refusal(videoId: VideoId) = "This video is available to members".takeIf { videoId == MEMBERS_VIDEO }

    override suspend fun watchInfo(videoId: VideoId) = WatchInfo(
        listOf(Chapter(0, "Launch"), Chapter(10_000, "Orbit")), playable.first { it.id == videoId }.channel, FLIGHT_NOTES,
        "100 views", "1 day ago", "100 views", "Jan 1, 2026", videos.filter { it.id != videoId }.take(4),
        CommentsEntry("comments:${videoId.value}:0"),
        listOf(link("0:00", TextTarget.Watch(videoId, 0)), link("the course",
            TextTarget.Web("https://www.youtube.com/playlist?list=${playlists.first().id}")),
            link("Start here", TextTarget.Watch(videoId, null, playlists.first().id)),
            link("Radio", TextTarget.Web("https://www.youtube.com/@radiolab"))),
    )

    private fun link(part: String, target: TextTarget) = FLIGHT_NOTES.indexOf(part).let { TextLink(it, it + part.length, target) }

    // Two pages of comments and two pages of replies. The first comment links a timestamp.
    override val comments = CommentProvider { cursor ->
        val (kind, id, page) = cursor.split(':')
        val video = VideoId(id)
        fun comment(key: String, author: String, text: String, links: List<TextLink> = emptyList()) =
            Comment("$id.$key", author, null, text, links, "1 day ago", "12")
        val stamp = "Liftoff at 0:05 was perfect"
        when ("$kind:$page") {
            "comments:0" -> CommentPage(listOf(
                comment("a", "@pilot", stamp, listOf(TextLink(stamp.indexOf("0:05"), stamp.indexOf("0:05") + 4,
                    TextTarget.Watch(video, 5)))).copy(replies = "2 replies", repliesFrom = "replies:$id:0", pinned = true),
                comment("b", "@navigator", "Clear skies"),
                // The first page is longer than a screen, as on YouTube, so a wrong scroll position shows.
            ) + (1..12).map { comment("d$it", "@crew", "Crew note $it") }, "comments:$id:1")
            "comments:1" -> CommentPage(listOf(comment("c", "@engineer", "Second page comment")), null)
            "replies:0" -> CommentPage(listOf(comment("a.1", "@tower", "First reply")), "replies:$id:1")
            else -> CommentPage(listOf(comment("a.2", "@ground", "Second reply")), null)
        }
    }

    override suspend fun captions(videoId: VideoId) =
        listOf(CaptionTrack("en", "English", false) { listOf(Caption(0, 19_000, "Liftoff")) })
    override suspend fun audioTracks(videoId: VideoId) = listOf("English", "Spanish").map { language ->
        AudioTrack(language, language, mediaUrl, null, emptyMap(), kotlin.time.Instant.DISTANT_FUTURE)
    }
    override suspend fun storyboard(videoId: VideoId): Storyboard? = null
    override suspend fun downloads(videoId: VideoId, fresh: Boolean): DownloadOptions {
        val sound = MediaFile(140, mediaUrl, track().size.toLong())
        val picture = MediaFile(136, mediaUrl, track().size.toLong())
        return DownloadOptions(playable.first { it.id == videoId }.title,
            listOf(1080, 720, 360).map { DownloadOption(FileType.MP4, picture, sound, it, 128) },
            listOf(DownloadOption(FileType.M4A, null, sound, null, 128), DownloadOption(FileType.OGG, null, sound, null, 137)))
    }
    override suspend fun read(file: MediaFile, from: Long, length: Int) =
        track().copyOfRange(from.toInt(), from.toInt() + length)
    override suspend fun invalidateDetails(videoId: VideoId) = Unit
    override suspend fun prewarm() = Unit
    override suspend fun discardIdleConnections() = Unit
    override fun pauseForRateLimit(retryAfter: String?) = Unit
}
