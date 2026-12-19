package io.github.artogai.graypipe.core

object YouTubeLink {
    private val link = Regex(
        """(?:https?://)?((?:(?:www|m|music)\.)?youtube\.com|(?:www\.)?youtu\.be)/([^\s#]+)(?:#\S*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val id = Regex("[A-Za-z0-9_-]{11}")

    fun publicUrl(video: VideoId, positionMs: Long? = null): String {
        val base = "https://youtu.be/${video.value}"
        return if (positionMs == null) base else "$base?t=${positionMs.coerceAtLeast(0) / 1000}"
    }

    fun parse(input: String): VideoId? {
        val (host, target) = link.matchEntire(input.trim())?.destructured ?: return null
        val path = target.substringBefore('?').removeSuffix("/")
        val value = when {
            host.endsWith("youtu.be", ignoreCase = true) -> path
            path == "watch" -> target.substringAfter('?', "").split('&')
                .singleOrNull { it.startsWith("v=") }?.substringAfter('=') ?: return null
            path.substringBefore('/') in setOf("shorts", "embed", "live") -> path.substringAfter('/')
            else -> return null
        }
        return value.takeIf(id::matches)?.let(::VideoId)
    }
}
