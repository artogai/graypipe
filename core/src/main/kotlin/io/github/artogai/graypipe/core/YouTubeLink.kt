package io.github.artogai.graypipe.core

/**
 * What a link opens: a video, a playlist, a video within a playlist, or a channel. [short] is a link to a Short.
 * [channel] is an ID, or a name as it stands in the address: `@name`, `c/name` or `user/name`.
 */
data class LinkTarget(
    val video: VideoId?, val playlist: String? = null, val short: Boolean = false, val channel: String? = null,
)

object YouTubeLink {
    private val link = Regex(
        """(?:https?://)?((?:(?:www|m|music)\.)?youtube\.com|(?:www\.)?youtu\.be)/([^\s#]+)(?:#\S*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val id = Regex("[A-Za-z0-9_-]{11}")
    private val channel = Regex("channel/UC[A-Za-z0-9_-]{22}|@[^/]+|(?:c|user)/[^/]+")
    // Mixes (RD) are endless and made for one viewer. Watch later (WL) and liked videos (LL) need sign-in and are too short to match.
    private val list = Regex("(?!RD)[A-Za-z0-9_-]{10,64}")

    fun publicUrl(video: VideoId, positionMs: Long? = null): String {
        val base = "https://youtu.be/${video.value}"
        return if (positionMs == null) base else "$base?t=${positionMs.coerceAtLeast(0) / 1000}"
    }

    /** Shared text often wraps the link in a title or punctuation. Return the first recognized link. */
    fun find(text: String): LinkTarget? = parse(text) ?: text.split(Regex("""\s+""")).firstNotNullOfOrNull { word ->
        parse(word.trim { !it.isLetterOrDigit() && it != '/' && it != '_' && it != '-' })
    }

    fun channelUrl(channel: String) = "https://www.youtube.com/" + if (isChannelId(channel)) "channel/$channel" else channel

    fun isChannelId(channel: String) = channel.matches(Regex("UC[A-Za-z0-9_-]{22}"))

    /** The ID if the playlist can open without sign-in. */
    fun playlist(id: String?) = id?.takeIf(list::matches)

    fun parse(input: String): LinkTarget? {
        val (host, target) = link.matchEntire(input.trim())?.destructured ?: return null
        val path = target.substringBefore('?').removeSuffix("/")
        fun query(name: String) = target.substringAfter('?', "").split('&')
            .singleOrNull { it.startsWith("$name=") }?.substringAfter('=')
        val playlist = playlist(query("list"))
        val short = host.endsWith("youtu.be", ignoreCase = true)
        // Any tab of a channel opens the channel.
        if (!short) channel.matchAt(path, 0)?.value?.takeIf { path.length == it.length || path[it.length] == '/' }
            ?.let { return LinkTarget(null, channel = it.removePrefix("channel/")) }
        val value = when {
            short -> path
            path == "playlist" || path == "embed/videoseries" -> return playlist?.let { LinkTarget(null, it) }
            path == "watch" -> query("v") ?: return null
            path.substringBefore('/') in setOf("shorts", "embed", "live") -> path.substringAfter('/')
            else -> return null
        }
        return value.takeIf(id::matches)?.let { LinkTarget(VideoId(it), playlist, short = path.startsWith("shorts/")) }
    }
}
