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
    return SearchVideo(VideoId(id), row.at("title").text() ?: return null,
        row.at("thumbnail", "thumbnails").image(), name, author,
        row.at("lengthText").text() ?: badge.at("text").text(), live,
        details(row.at("shortViewCountText").text() ?: row.at("viewCountText").text(), row.at("publishedTimeText").text()))
}

private fun lockup(row: JsonElement, owner: Channel?, recommendation: Boolean = false): SearchVideo? {
    if (row.at("contentType").str() != "LOCKUP_CONTENT_TYPE_VIDEO") return null
    val id = row.at("contentId").str()?.takeIf(videoId::matches) ?: return null
    val thumb = row.at("contentImage", "thumbnailViewModel")
    val badge = thumb.at("overlays").list().firstNotNullOfOrNull {
        it.at("thumbnailBottomOverlayViewModel", "badges").list().firstOrNull().at("thumbnailBadgeViewModel")
    }
    val meta = row.at("metadata", "lockupMetadataViewModel")
    val rows = meta.at("metadata", "contentMetadataViewModel", "metadataRows").list()
    val parts = rows
        .flatMap { it.at("metadataParts").list() }.map { it.at("text") }
    val by = parts.firstOrNull()
    val authorId = by.at("commandRuns").list().firstOrNull()
        .at("onTap","innertubeCommand","browseEndpoint","browseId").str()?.takeIf(channelId::matches)
    val hasByline = authorId != null || (recommendation && rows.size >= 2)
    val author = owner ?: authorId?.let { id -> by.text()?.let { Channel(id, it) } }
    return SearchVideo(VideoId(id), meta.at("title").text() ?: return null,
        thumb.at("image", "sources").image(), author?.title ?: by.text()?.takeIf { hasByline }, author, badge.at("text").str(),
        badge.at("badgeStyle").str()?.contains("LIVE") == true,
        parts.drop(if (hasByline) 1 else 0).mapNotNull { it.text() }.joinToString(" · ").ifBlank { null })
}

internal fun parseSearch(body: String, feed: Feed): SearchPage {
    val root = Json.parseToJsonElement(body)
    val owner = (feed as? Feed.Uploads)?.channel
    val filter = (feed as? Feed.Query)?.filter
    val tabs = root.at("contents", "twoColumnBrowseResultsRenderer", "tabs").list()
    val grid = tabs.firstNotNullOfOrNull { it.at("tabRenderer", "content", "richGridRenderer", "contents") }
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
                ?: row.at("lockupViewModel")?.let { lockup(it, owner) } ?: continue
            if (filter == SearchFilter.CHANNELS && item !is Channel) continue
            if (filter == SearchFilter.VIDEOS && item !is SearchVideo) continue
            items += item
        }
    }
    return SearchPage(items.distinctBy { it.key }, next, correction)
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
            if (compact?.at("upcomingEventData") != null) return@mapNotNull null
            compact?.let { video(it, null) } ?: row.at("lockupViewModel")?.let { lockup(it, null, recommendation = true) }
        }.filter { it.id != id }.distinctBy { it.id }
    return WatchInfo(parseChapters(root), channel,
        secondary.at("attributedDescription").text() ?: secondary.at("description").text(),
        views.at("shortViewCount").text() ?: views.at("viewCount").text(),
        primary.at("relativeDateText").text() ?: primary.at("dateText").text(),
        views.at("viewCount").text(), primary.at("dateText").text(), related)
}
