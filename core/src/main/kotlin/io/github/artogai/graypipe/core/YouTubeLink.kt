package io.github.artogai.graypipe.core

/** What a link opens: a video, a playlist, or a video within a playlist. [short] is a link to a Short. */
data class LinkTarget(val video: VideoId?, val playlist: String? = null, val short: Boolean = false)

object YouTubeLink {
    private val link = Regex(
        """(?:https?://)?((?:(?:www|m|music)\.)?youtube\.com|(?:www\.)?youtu\.be)/([^\s#]+)(?:#\S*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val id = Regex("[A-Za-z0-9_-]{11}")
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

    /** The ID if the playlist can open without sign-in. */
    fun playlist(id: String?) = id?.takeIf(list::matches)

    fun parse(input: String): LinkTarget? {
        val (host, target) = link.matchEntire(input.trim())?.destructured ?: return null
        val path = target.substringBefore('?').removeSuffix("/")
        fun query(name: String) = target.substringAfter('?', "").split('&')
            .singleOrNull { it.startsWith("$name=") }?.substringAfter('=')
        val playlist = playlist(query("list"))
        val value = when {
            host.endsWith("youtu.be", ignoreCase = true) -> path
            path == "playlist" || path == "embed/videoseries" -> return playlist?.let { LinkTarget(null, it) }
            path == "watch" -> query("v") ?: return null
            path.substringBefore('/') in setOf("shorts", "embed", "live") -> path.substringAfter('/')
            else -> return null
        }
        return value.takeIf(id::matches)?.let { LinkTarget(VideoId(it), playlist, short = path.startsWith("shorts/")) }
    }
}
