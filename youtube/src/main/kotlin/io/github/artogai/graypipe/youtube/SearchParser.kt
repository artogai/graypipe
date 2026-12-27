package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun JsonElement?.at(vararg keys: String) =
    keys.fold(this) { e, key -> (e as? JsonObject)?.get(key) }
private fun JsonElement?.list() = (this as? JsonArray).orEmpty()
internal fun JsonElement?.str() = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonElement?.text() = at("simpleText").str() ?: at("content").str()
    ?: at("runs").list().joinToString("") { it.at("text").str().orEmpty() }.takeIf { it.isNotBlank() }

private fun imageUrl(raw: String): String? {
    val url = (if (raw.startsWith("//")) "https:$raw" else raw).toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        !(url.host.endsWith(".ytimg.com") || url.host == "yt3.ggpht.com" || url.host == "yt3.googleusercontent.com")
    ) return null
    return url.toString()
}

private fun JsonElement?.image(): String? = list().mapNotNull { item ->
    val url = item.at("url").str()?.let(::imageUrl) ?: return@mapNotNull null
    (item.at("width").str()?.toIntOrNull() ?: 0) to url
}.minByOrNull { kotlin.math.abs(it.first - 360) }?.second

private val channelId = Regex("UC[0-9A-Za-z_-]{22}")
private val videoId = Regex("[0-9A-Za-z_-]{11}")
private fun details(vararg parts: String?) = parts.filterNotNull().joinToString(" · ").ifBlank { null }

private fun channel(row: JsonElement): Channel? {
    val id = row.at("channelId").str()?.takeIf(channelId::matches) ?: return null
    val title = row.at("title").text() ?: return null
    return Channel(id, title, row.at("thumbnail", "thumbnails").image(),
        details(row.at("subscriberCountText").text(), row.at("videoCountText").text()))
}

private fun video(row: JsonElement, owner: Channel?): SearchVideo? {
    val id = row.at("videoId").str()?.takeIf(videoId::matches) ?: return null
    val by = row.at("ownerText") ?: row.at("shortBylineText") ?: row.at("longBylineText")
    val name = by.text() ?: owner?.title
    val authorId = by.at("runs").list().firstOrNull().at("navigationEndpoint","browseEndpoint","browseId").str()
    val author = owner ?: if (name != null && authorId != null && channelId.matches(authorId)) Channel(authorId, name,
        row.at("channelThumbnailSupportedRenderers", "channelThumbnailWithLinkRenderer", "thumbnail", "thumbnails").image()) else null
    val badge = row.at("thumbnailOverlays").list().firstNotNullOfOrNull { it.at("thumbnailOverlayTimeStatusRenderer") }
    val live = badge.at("style").str() == "LIVE" ||
        row.at("badges").list().any { it.at("metadataBadgeRenderer", "style").str() == "BADGE_STYLE_TYPE_LIVE_NOW" }
    val upcoming = !live && (row.at("upcomingEventData") != null || badge.at("style").str() == "UPCOMING")
    return SearchVideo(VideoId(id), row.at("title").text() ?: row.at("headline").text() ?: return null,
        row.at("thumbnail", "thumbnails").image(), name, author,
        if (upcoming) null else (row.at("lengthText").text() ?: badge.at("text").text()).asDuration(), live,
        details(row.at("shortViewCountText").text() ?: row.at("viewCountText").text(), row.at("publishedTimeText").text()),
        upcoming, members = row.at("badges").list().any { it.at("metadataBadgeRenderer", "style").str() == "BADGE_STYLE_TYPE_MEMBERS_ONLY" })
}

// The time badge also carries words such as "PREMIERE" while a premiere airs. Keep only times, as NewPipe does.
private val clock = Regex("""\d+(:\d{2}){1,2}""")
private fun String?.asDuration() = this?.trim()?.takeIf(clock::matches)

private fun lockup(row: JsonElement, owner: Channel?, recommendation: Boolean = false): SearchVideo? {
    if (row.at("contentType").str() != "LOCKUP_CONTENT_TYPE_VIDEO") return null
    val id = row.at("contentId").str()?.takeIf(videoId::matches) ?: return null
    val thumb = row.at("contentImage", "thumbnailViewModel")
    val badge = thumb.at("overlays").list().firstNotNullOfOrNull {
        it.at("thumbnailBottomOverlayViewModel", "badges").list().firstOrNull().at("thumbnailBadgeViewModel")
    }
    val meta = row.at("metadata", "lockupMetadataViewModel")
    val style = badge.at("badgeStyle").str()
    val live = style?.contains("LIVE") == true
    val duration = badge.at("text").str()
    // WEB uses the default time badge for localized "Upcoming" text as well as durations.
    val upcoming = !live && (row.at("upcomingEventData") != null || style?.contains("UPCOMING") == true ||
        (style == "THUMBNAIL_OVERLAY_BADGE_STYLE_DEFAULT" && duration?.none(Char::isDigit) == true))
    val rows = meta.at("metadata", "contentMetadataViewModel", "metadataRows").list()
    val parts = rows
        .flatMap { it.at("metadataParts").list() }.map { it.at("text") }
    val by = parts.firstOrNull()
    val authorId = by.at("commandRuns").list().firstOrNull()
        .at("onTap","innertubeCommand","browseEndpoint","browseId").str()?.takeIf(channelId::matches)
    val hasByline = authorId != null || (recommendation && rows.size >= 2)
    val author = owner ?: authorId?.let { id -> by.text()?.let { Channel(id, it) } }
    return SearchVideo(VideoId(id), meta.at("title").text() ?: return null,
        thumb.at("image", "sources").image(), author?.title ?: by.text()?.takeIf { hasByline }, author,
        duration.takeUnless { upcoming }.asDuration(), live,
        parts.drop(if (hasByline) 1 else 0).mapNotNull { it.text() }.joinToString(" · ").ifBlank { null }, upcoming,
        // Early access for members has the same badge until the video opens to everyone.
        members = rows.flatMap { it.at("badges").list() }.any { it.at("badgeViewModel", "badgeStyle").str() == "BADGE_MEMBERS_ONLY" })
}

private fun JsonElement.channelTab(): ChannelTab? {
    val endpoint = at("endpoint")
    val path = endpoint.at("commandMetadata", "webCommandMetadata", "url").str()
        ?.substringBefore('?')?.trimEnd('/')?.substringAfterLast('/')
    return when (path) {
        "videos" -> ChannelTab.VIDEOS
        "streams" -> ChannelTab.LIVE
        "shorts" -> ChannelTab.SHORTS
        "playlists" -> ChannelTab.PLAYLISTS
        else -> ChannelTab.entries.find { it.browseParams == endpoint.at("browseEndpoint", "params").str() }
    }
}

private fun shortVideo(row: JsonElement, owner: Channel?): SearchVideo? {
    val id = row.at("onTap", "innertubeCommand", "reelWatchEndpoint", "videoId").str()
        ?.takeIf(videoId::matches) ?: return null
    val metadata = row.at("overlayMetadata")
    val title = metadata.at("primaryText").text() ?: return null
    val image = row.at("thumbnailViewModel", "thumbnailViewModel", "image", "sources").image()
        ?: row.at("thumbnail", "sources").image()
    return SearchVideo(VideoId(id), title, image, owner?.title, owner, null, false,
        // A playlist keeps the views in another field than the Shorts tab.
        metadata.at("secondaryText").text()
            ?: metadata.at("secondRow", "metadataParts").list().firstOrNull().at("text").text(), short = true)
}

private val playlistId = Regex("[0-9A-Za-z_-]{12,64}")
private val playlistTypes = setOf("PLAYLIST", "COURSE", "PODCAST").map { "LOCKUP_CONTENT_TYPE_$it" }

private fun playlist(row: JsonElement, owner: Channel?): Playlist? {
    if (row.at("contentType").str() !in playlistTypes) return null
    val id = row.at("contentId").str()?.takeIf(playlistId::matches) ?: return null
    val thumb = row.at("contentImage", "collectionThumbnailViewModel", "primaryThumbnail", "thumbnailViewModel")
    val count = thumb.at("overlays").list().firstNotNullOfOrNull {
        it.at("thumbnailOverlayBadgeViewModel", "thumbnailBadges").list().firstOrNull().at("thumbnailBadgeViewModel", "text").str()
    }
    return Playlist(id, row.at("metadata", "lockupMetadataViewModel", "title").text() ?: return null,
        thumb.at("image", "sources").image(), owner, count)
}

/** Playlists lie in one grid, or in shelves when the channel groups them. */
private fun JsonElement?.playlistRows(): JsonArray? = list().flatMap { it.at("itemSectionRenderer", "contents").list() }
    .flatMap { entry ->
        val shelf = entry.at("shelfRenderer", "content")
        (entry.at("gridRenderer", "items") ?: shelf.at("gridRenderer", "items") ?: shelf.at("horizontalListRenderer", "items")).list()
    }.takeIf { it.isNotEmpty() }?.let(::JsonArray)

private fun JsonElement.cursor(): String? {
    val old = at("continuationItemRenderer", "continuationEndpoint")
    return old.at("continuationCommand", "token").str()
        ?: old.at("commandExecutorCommand", "commands").list().firstNotNullOfOrNull { it.at("continuationCommand", "token").str() }
        ?: at("continuationItemViewModel", "continuationCommand", "innertubeCommand", "continuationCommand", "token").str()
}

internal fun parseChannelId(body: String): String? = Json.parseToJsonElement(body)
    .at("endpoint", "browseEndpoint", "browseId").str()?.takeIf(channelId::matches)

internal fun parsePlaylist(body: String): SearchPage {
    val root = Json.parseToJsonElement(body)
    val sections = root.at("contents", "twoColumnBrowseResultsRenderer", "tabs").list()
        .firstNotNullOfOrNull { it.at("tabRenderer", "content", "sectionListRenderer", "contents") }
    // A short playlist also has a cursor beside its section. It leads to an empty response, so read only the one in the list.
    val rows = sections?.list()?.flatMap { it.at("itemSectionRenderer", "contents").list() }?.flatMap { entry ->
        (entry.at("richGridRenderer", "contents") ?: entry.at("playlistVideoListRenderer", "contents"))?.list() ?: listOf(entry)
    } ?: root.at("onResponseReceivedActions").list().firstNotNullOfOrNull {
        it.at("appendContinuationItemsAction", "continuationItems")
    }?.list() ?: throw SearchFailure(SearchProblem.FORMAT)
    val items = rows.map { it.at("richItemRenderer", "content") ?: it }.mapNotNull { row ->
        row.at("lockupViewModel")?.let { lockup(it, null) }
            ?: row.at("shortsLockupViewModel")?.let { shortVideo(it, null) }
            ?: row.at("playlistVideoRenderer")?.let { video(it, null) }
    }
    return SearchPage(items.distinctBy { it.key }, rows.firstNotNullOfOrNull { it.cursor() },
        title = root.at("metadata", "playlistMetadataRenderer", "title").str())
}

internal fun parseSearch(body: String, feed: Feed): SearchPage {
    val root = Json.parseToJsonElement(body)
    val uploads = feed as? Feed.Uploads
    val named = uploads?.let {
        root.at("metadata", "channelMetadataRenderer")?.let { about ->
            about.at("title").str()?.let { name -> Channel(it.channel.id, name, about.at("avatar", "thumbnails").image()) }
        }
    }
    val owner = uploads?.channel?.named(named)
    val filter = (feed as? Feed.Query)?.filter
    val tabs = root.at("contents", "twoColumnBrowseResultsRenderer", "tabs").list().mapNotNull { it.at("tabRenderer") }
    val available = tabs.mapNotNull { it.channelTab() }.distinct().sorted().takeIf { known ->
        known.isNotEmpty() || tabs.any { it.at("endpoint", "commandMetadata", "webCommandMetadata", "url").str() != null }
    }
    val target = uploads?.tab ?: available?.firstOrNull() ?: ChannelTab.VIDEOS
    val content = tabs.firstOrNull { it.channelTab() == target }?.at("content")
    val grid = (if (target == ChannelTab.PLAYLISTS) content.at("sectionListRenderer", "contents").playlistRows()
        else content.at("richGridRenderer", "contents"))
        ?: if (available == null) tabs.firstNotNullOfOrNull { it.at("content", "richGridRenderer", "contents") } else null
    // Only use a grid that belongs to the requested tab. Never seed subscriptions from Home or Live.
    if (uploads != null && available != null && grid == null &&
        (target !in available || uploads.tab == null && target != ChannelTab.VIDEOS)) {
        return SearchPage(emptyList(), null, channelTabs = available, owner = named)
    }
    val actions = root.at("onResponseReceivedCommands") ?: root.at("onResponseReceivedActions")
    val rows = root.at("contents","twoColumnSearchResultsRenderer","primaryContents","sectionListRenderer","contents")
        ?: grid ?: actions.list().firstNotNullOfOrNull { it.at("appendContinuationItemsAction","continuationItems") }
        ?: throw SearchFailure(SearchProblem.FORMAT)
    if (rows !is JsonArray) throw SearchFailure(SearchProblem.FORMAT)
    var correction: String? = null
    var next: String? = null
    val items = mutableListOf<SearchItem>()
    // Only direct rows count. Nested recommendations and Shorts shelves are separate rankings.
    for (section in rows) {
        section.at("continuationItemRenderer","continuationEndpoint","continuationCommand","token").str()?.let { next = it }
        val contents = section.at("itemSectionRenderer","contents")?.list() ?: listOf(section)
        for (entry in contents) {
            val row = entry.at("richItemRenderer", "content") ?: entry
            row.at("showingResultsForRenderer","correctedQuery").text()?.let { correction = it }
            val item = row.at("videoRenderer")?.let { video(it, owner) }
                ?: row.at("channelRenderer")?.let { channel(it) }
                ?: row.at("lockupViewModel")?.let { if (target == ChannelTab.PLAYLISTS) playlist(it, owner) else lockup(it, owner) }
                ?: if (uploads != null && target == ChannelTab.SHORTS) {
                    row.at("shortsLockupViewModel")?.let { shortVideo(it, uploads.channel) }
                        ?: row.at("reelItemRenderer")?.let { video(it, uploads.channel) }?.copy(short = true)
                } else null
            if (item == null) continue
            if (filter == SearchFilter.CHANNELS && item !is Channel) continue
            if (filter == SearchFilter.VIDEOS && item !is SearchVideo) continue
            items += item
        }
    }
    return SearchPage(items.distinctBy { it.key }, next, correction, available, owner = named)
}

internal fun channelMetadata(body: String, channel: Channel): Channel {
    val meta = Json.parseToJsonElement(body).at("metadata", "channelMetadataRenderer") ?: return channel
    val id = meta.at("externalId").str()
    if (id != null && id != channel.id) throw SearchFailure(SearchProblem.FORMAT)
    return channel.copy(title = meta.at("title").str() ?: channel.title,
        image = meta.at("avatar", "thumbnails").image() ?: channel.image)
}

// Only the secondary watch column contains recommendations. Avoid playlist, ad and comment panels.
internal fun parseWatchInfo(body: String, id: VideoId): WatchInfo {
    val root = Json.parseToJsonElement(body)
    val watch = root.at("contents", "twoColumnWatchNextResults")
    val rows = watch.at("results", "results", "contents").list()
    val primary = rows.firstNotNullOfOrNull { it.at("videoPrimaryInfoRenderer") }
    val secondary = rows.firstNotNullOfOrNull { it.at("videoSecondaryInfoRenderer") }
    val owner = secondary.at("owner", "videoOwnerRenderer")
    // A video of several channels has a dialog that lists them in place of the owner. The first one leads.
    val lead = owner.at("navigationEndpoint", "showDialogCommand", "panelLoadingStrategy", "inlineContent", "dialogViewModel",
        "customContent", "listViewModel", "listItems").list().firstOrNull().at("listItemViewModel")
    val name = owner.at("title").text() ?: lead.at("title").text()
    val creator = (owner.at("navigationEndpoint", "browseEndpoint") ?: lead.at("title", "commandRuns").list().firstOrNull()
        .at("onTap", "innertubeCommand", "browseEndpoint")).at("browseId").str()
    val channel = if (creator != null && channelId.matches(creator) && name != null)
        Channel(creator, name, owner.at("thumbnail", "thumbnails").image()
            ?: lead.at("leadingAccessory", "avatarViewModel", "image", "sources").image()) else null
    val views = primary.at("viewCount", "videoViewCountRenderer")
    val related = watch.at("secondaryResults", "secondaryResults", "results").list()
        .flatMap { it.at("itemSectionRenderer", "contents")?.list() ?: listOf(it) }
        .mapNotNull { row ->
            val compact = row.at("compactVideoRenderer") ?: row.at("videoRenderer")
            compact?.let { video(it, null) } ?: row.at("lockupViewModel")?.let { lockup(it, null, recommendation = true) }
        }.filter { it.id != id }.distinctBy { it.id }
    val linked = secondary.at("attributedDescription")
    val description = linked.text()
    return WatchInfo(parseChapters(root), channel, description ?: secondary.at("description").text(),
        views.at("shortViewCount").text() ?: views.at("viewCount").text(),
        primary.at("relativeDateText").text() ?: primary.at("dateText").text(),
        views.at("viewCount").text(), primary.at("dateText").text(), related, commentsEntry(rows),
        description?.let { linked.links(it) }.orEmpty())
}

private fun JsonElement?.token() = at("continuationCommand", "token").str()

// The watch column holds the first comment cursor, or YouTube's message when comments are off.
private fun commentsEntry(rows: List<JsonElement>): CommentsEntry? {
    val section = rows.firstNotNullOfOrNull { row ->
        row.at("itemSectionRenderer")?.takeIf { it.at("targetId").str() == "comments-section" }
    } ?: return null
    val contents = section.at("contents").list()
    val first = contents.firstNotNullOfOrNull { it.at("continuationItemRenderer", "continuationEndpoint").token() }
    val message = contents.firstNotNullOfOrNull { it.at("messageRenderer", "text").text() }
    return CommentsEntry(first, message.takeIf { first == null })
}

// Comment pages list view models whose data sits in entity mutations, keyed by the view model's keys.
// Replies are flat: YouTube has a single reply level. Several endpoints can arrive; the header comes first.
internal fun parseComments(body: String): CommentPage {
    val root = Json.parseToJsonElement(body)
    val items = root.at("onResponseReceivedEndpoints").list().flatMap {
        (it.at("reloadContinuationItemsCommand") ?: it.at("appendContinuationItemsAction")).at("continuationItems").list()
    }
    val entities = root.at("frameworkUpdates", "entityBatchUpdate", "mutations").list()
        .mapNotNull { m -> m.at("entityKey").str()?.let { it to m.at("payload") } }.toMap()
    val comments = items.mapNotNull { item ->
        val thread = item.at("commentThreadRenderer")
        val model = thread.at("commentViewModel", "commentViewModel") ?: item.at("commentViewModel") ?: return@mapNotNull null
        requireNotNull(comment(model, thread.at("replies", "commentRepliesRenderer"), entities)) { "Comment entity missing" }
    }
    val last = items.lastOrNull().at("continuationItemRenderer")
    val next = last.at("button", "buttonRenderer", "command").token() ?: last.at("continuationEndpoint").token()
    return CommentPage(comments.distinctBy { it.id }, next)
}

private fun comment(model: JsonElement, replies: JsonElement?, entities: Map<String, JsonElement?>): Comment? {
    val entity = entities[model.at("commentKey").str()].at("commentEntityPayload") ?: return null
    val properties = entity.at("properties")
    val author = entity.at("author")
    val content = properties.at("content")
    val text = (content.at("content") as? JsonPrimitive)?.contentOrNull.orEmpty()
    val name = author.at("displayName").str() ?: return null
    // The avatar URL asks for an 8 px image. Request one sharp enough for the row.
    val avatar = author.at("avatarThumbnailUrl").str()?.replace(Regex("=s\\d+"), "=s88")?.let(::imageUrl)
    val channel = author.at("channelId").str()?.takeIf(channelId::matches)?.let { Channel(it, name, avatar) }
    val links = content.links(text)
    val state = entities[model.at("toolbarStateKey").str()].at("engagementToolbarStateEntityPayload")
    return Comment(
        properties.at("commentId").str() ?: model.at("commentId").str() ?: return null,
        name, channel, text, links, properties.at("publishedTime").str(),
        entity.at("toolbar", "likeCountNotliked").str(),
        replies.at("viewReplies", "buttonRenderer", "text").text(),
        replies.at("contents").list().firstNotNullOfOrNull { it.at("continuationItemRenderer", "continuationEndpoint").token() },
        pinned = model.at("pinnedText") != null,
        hearted = state.at("heartState").str() == "TOOLBAR_HEART_STATE_HEARTED",
        byCreator = author.at("isCreator").str() == "true",
    )
}

// Comments and descriptions mark their links in the same way.
private fun JsonElement?.links(text: String) = at("commandRuns").list().mapNotNull { run ->
    val start = run.at("startIndex").str()?.toIntOrNull() ?: return@mapNotNull null
    val end = start + (run.at("length").str()?.toIntOrNull() ?: return@mapNotNull null)
    if (start < 0 || end > text.length || end <= start) return@mapNotNull null
    textTarget(run.at("onTap", "innertubeCommand"), text.substring(start, end))?.let { TextLink(start, end, it) }
}

private val timestamp = Regex("""\W*\d+(:\d\d)+\W*""")

private fun textTarget(command: JsonElement?, label: String): TextTarget? {
    command.at("watchEndpoint")?.let { watch ->
        val id = watch.at("videoId").str()?.takeIf(videoId::matches) ?: return null
        // YouTube leaves the time out at 0:00, as in a link without a time.
        return TextTarget.Watch(VideoId(id), watch.at("startTimeSeconds").str()?.toIntOrNull() ?: 0.takeIf { timestamp.matches(label) },
            YouTubeLink.playlist(watch.at("playlistId").str()))
    }
    val page = command.at("browseEndpoint", "browseId").str()
    // Descriptions pad the name and put a slash before it, or wrap it in text direction marks.
    if (page != null && channelId.matches(page)) return TextTarget.Author(
        Channel(page, label.trim { it.isWhitespace() || it in "/\u202a\u202c" }))
    if (page?.startsWith("VL") == true) return TextTarget.Web("https://www.youtube.com/playlist?list=" + page.drop(2))
    // External links go through a YouTube redirect. Open the destination directly.
    val raw = command.at("urlEndpoint", "url").str()?.toHttpUrlOrNull() ?: return null
    val url = if (raw.host.endsWith("youtube.com") && raw.encodedPath == "/redirect") raw.queryParameter("q")?.toHttpUrlOrNull() ?: return null
        else raw
    return TextTarget.Web(url.toString()).takeIf { url.scheme == "https" || url.scheme == "http" }
}
