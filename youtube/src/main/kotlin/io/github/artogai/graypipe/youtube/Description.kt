package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlinx.serialization.json.Json

/** The text as the author wrote it. The watch page has it translated, a player response does not. */
internal data class Description(val text: String, val seconds: Int)

internal fun parseDescription(body: String, id: VideoId): Description? {
    val details = Json.parseToJsonElement(body).at("videoDetails")
    if (details.at("videoId").str() != id.value) return null
    val text = details.at("shortDescription").str()?.takeIf(String::isNotBlank) ?: return null
    return Description(text, details.at("lengthSeconds").str()?.toIntOrNull() ?: 0)
}

// Addresses come first, so a time or a name inside one is not a link of its own.
private val part = Regex(
    """(https?://[^\s<>"«»“”]+)|(?<![\w:./-])(?:(\d{1,2}):([0-5]\d)|(\d{1,3})):([0-5]\d)(?![\w:])|(?<![\w@./])(@[\w.·-]+)""",
    setOf(RegexOption.IGNORE_CASE),
)
private val start = Regex("""[?&]t=(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s?)?(?![^&#])""")

/** Shows [original] in place of a translation, which also breaks times: 04:00 became 4:00 AM. */
internal fun WatchInfo.original(original: Description?, video: VideoId): WatchInfo {
    if (original == null) return this
    val text = original.text
    // The page marks the mentions that are channels. Other names may belong to other sites.
    val channels = links.mapNotNull { (it.target as? TextTarget.Author)?.channel }.associateBy { it.title.lowercase() }
    val found = part.findAll(text).mapNotNull { match ->
        val (address, hours, minutes, onlyMinutes, seconds, name) = match.destructured
        if (address.isNotEmpty()) {
            val url = address.withoutPunctuation()
            return@mapNotNull TextLink(match.range.first, match.range.first + url.length, target(url, channels))
        }
        if (name.isNotEmpty()) {
            val handle = name.trimEnd('.', '-', '·')
            val channel = channels[handle.lowercase()] ?: return@mapNotNull null
            return@mapNotNull TextLink(match.range.first, match.range.first + handle.length, TextTarget.Author(channel))
        }
        val time = (hours.ifEmpty { "0" }.toInt() * 60 + minutes.ifEmpty { onlyMinutes }.toInt()) * 60 + seconds.toInt()
        TextLink(match.range.first, match.range.last + 1, TextTarget.Watch(video, time)).takeIf { time < original.seconds }
    }
    return copy(description = text, links = found.toList())
}

private fun target(url: String, channels: Map<String, Channel>): TextTarget {
    val link = YouTubeLink.parse(url)
    channels[link?.channel?.lowercase()]?.let { return TextTarget.Author(it) }
    val video = link?.video
    // Only the address knows a Short.
    if (video == null || link.short) return TextTarget.Web(url)
    val seconds = start.find(url)?.destructured?.let { (h, m, s) ->
        if (h.isEmpty() && m.isEmpty() && s.isEmpty()) null
        else (h.toIntOrNull() ?: 0) * 3600 + (m.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
    }
    return TextTarget.Watch(video, seconds, link.playlist)
}

/** A bracket at the end belongs to the address only if it was opened there. */
private fun String.withoutPunctuation(): String {
    var end = this
    while (end.last() in ".,;:!?'…*" || end.last() == ')' && end.count { it == ')' } > end.count { it == '(' }) end = end.dropLast(1)
    return end
}
