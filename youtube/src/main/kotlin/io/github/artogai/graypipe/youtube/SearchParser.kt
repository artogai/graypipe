package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private fun JsonElement?.at(vararg keys: String) =
    keys.fold(this) { e, key -> (e as? JsonObject)?.get(key) }
private fun JsonElement?.list() = (this as? JsonArray).orEmpty()
private fun JsonElement?.str() = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonElement?.text() = at("simpleText").str() ?: at("content").str()
    ?: at("runs").list().joinToString("") { it.at("text").str().orEmpty() }.takeIf { it.isNotBlank() }

private fun JsonElement?.image(): String? = list().mapNotNull { item ->
    val raw = item.at("url").str() ?: return@mapNotNull null
    val url = (if (raw.startsWith("//")) "https:$raw" else raw).toHttpUrlOrNull() ?: return@mapNotNull null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        !(url.host.endsWith(".ytimg.com") || url.host == "yt3.ggpht.com" || url.host == "yt3.googleusercontent.com")
    ) return@mapNotNull null
    (item.at("width").str()?.toIntOrNull() ?: 0) to url.toString()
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
        upcoming)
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
        parts.drop(if (hasByline) 1 else 0).mapNotNull { it.text() }.joinToString(" · ").ifBlank { null }, upcoming)
}

private fun JsonElement.channelTab(): ChannelTab? {
    val endpoint = at("endpoint")
    val path = endpoint.at("commandMetadata", "webCommandMetadata", "url").str()
        ?.substringBefore('?')?.trimEnd('/')?.substringAfterLast('/')
    return when (path) {
        "videos" -> ChannelTab.VIDEOS
        "streams" -> ChannelTab.LIVE
        "shorts" -> ChannelTab.SHORTS
        else -> ChannelTab.entries.find { it.browseParams == endpoint.at("browseEndpoint", "params").str() }
    }
}

private fun shortVideo(row: JsonElement, owner: Channel): SearchVideo? {
    val id = row.at("onTap", "innertubeCommand", "reelWatchEndpoint", "videoId").str()
        ?.takeIf(videoId::matches) ?: return null
    val metadata = row.at("overlayMetadata")
    val title = metadata.at("primaryText").text() ?: return null
    val image = row.at("thumbnailViewModel", "thumbnailViewModel", "image", "sources").image()
        ?: row.at("thumbnail", "sources").image()
    return SearchVideo(VideoId(id), title, image, owner.title, owner, null, false, metadata.at("secondaryText").text())
}

internal fun parseSearch(body: String, feed: Feed): SearchPage {
    val root = Json.parseToJsonElement(body)
    val uploads = feed as? Feed.Uploads
    val owner = uploads?.channel
    val filter = (feed as? Feed.Query)?.filter
    val tabs = root.at("contents", "twoColumnBrowseResultsRenderer", "tabs").list().mapNotNull { it.at("tabRenderer") }
    val available = tabs.mapNotNull { it.channelTab() }.distinct().sorted().takeIf { known ->
        known.isNotEmpty() || tabs.any { it.at("endpoint", "commandMetadata", "webCommandMetadata", "url").str() != null }
    }
    val target = uploads?.tab ?: available?.firstOrNull() ?: ChannelTab.VIDEOS
    val grid = tabs.firstOrNull { it.channelTab() == target }?.at("content", "richGridRenderer", "contents")
        ?: if (available == null) tabs.firstNotNullOfOrNull { it.at("content", "richGridRenderer", "contents") } else null
    // Only use a grid that belongs to the requested tab. Never seed subscriptions from Home or Live.
    if (uploads != null && available != null && grid == null &&
        (target !in available || uploads.tab == null && target != ChannelTab.VIDEOS)) {
        return SearchPage(emptyList(), null, channelTabs = available)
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
                ?: row.at("lockupViewModel")?.let { lockup(it, owner) }
                ?: if (uploads != null && target == ChannelTab.SHORTS) {
                    row.at("shortsLockupViewModel")?.let { shortVideo(it, uploads.channel) }
                        ?: row.at("reelItemRenderer")?.let { video(it, uploads.channel) }
                } else null
            if (item == null) continue
            if (filter == SearchFilter.CHANNELS && item !is Channel) continue
            if (filter == SearchFilter.VIDEOS && item !is SearchVideo) continue
            items += item
        }
    }
    return SearchPage(items.distinctBy { it.key }, next, correction, available)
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
    val name = owner.at("title").text()
    val creator = owner.at("navigationEndpoint", "browseEndpoint", "browseId").str()
    val channel = if (creator != null && channelId.matches(creator) && name != null)
        Channel(creator, name, owner.at("thumbnail", "thumbnails").image()) else null
    val views = primary.at("viewCount", "videoViewCountRenderer")
    val related = watch.at("secondaryResults", "secondaryResults", "results").list()
        .flatMap { it.at("itemSectionRenderer", "contents")?.list() ?: listOf(it) }
        .mapNotNull { row ->
            val compact = row.at("compactVideoRenderer") ?: row.at("videoRenderer")
            compact?.let { video(it, null) } ?: row.at("lockupViewModel")?.let { lockup(it, null, recommendation = true) }
        }.filter { it.id != id }.distinctBy { it.id }
    return WatchInfo(parseChapters(root), channel,
        secondary.at("attributedDescription").text() ?: secondary.at("description").text(),
        views.at("shortViewCount").text() ?: views.at("viewCount").text(),
        primary.at("relativeDateText").text() ?: primary.at("dateText").text(),
        views.at("viewCount").text(), primary.at("dateText").text(), related)
}
