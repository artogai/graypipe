package io.github.artogai.graypipe.core

import java.io.File
import java.time.Instant

/**
 * Process-wide diagnostics. The app installs a sink that writes logcat and a small file.
 * Never pass video or channel IDs, titles, headers or signed links.
 */
object Diagnostics {
    fun interface Sink {
        fun write(area: String, message: String, error: Throwable?)
    }

    @Volatile var sink = Sink { _, _, _ -> }

    fun info(area: String, message: String) = sink.write(area, message, null)

    fun warn(area: String, message: String, error: Throwable? = null) = sink.write(area, message, error)

    // Report a recurring problem with its stack once per process, then by type only.
    private val reported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun warnOnce(area: String, message: String, error: Throwable) {
        val first = reported.add("$area:$message:${error::class.java.name}")
        warn(area, "$message: ${error::class.java.simpleName}", error.takeIf { first })
    }
}

private val query = Regex("""(https?://[^\s?#"'<>]+)([?#])[^\s"'<>]*""")

/** Keep scheme, host and path of links. Queries and fragments may hold signatures or positions. */
fun sanitize(text: String) = query.replace(text) { "${it.groupValues[1]}${it.groupValues[2]}…" }

/** Two rotating plain-text files, each at most [maxBytes]. Callers serialize writes. */
class DiagnosticLog(private val folder: File, private val maxBytes: Long = 512 * 1024, private val clock: () -> Long) {
    private val current = File(folder, "diagnostics.log")
    private val previous = File(folder, "diagnostics.1.log")

    @Synchronized
    fun write(area: String, message: String, error: Throwable? = null) {
        val text = buildString {
            append(Instant.ofEpochMilli(clock())).append(' ').append(area).append(' ').append(message).append('\n')
            error?.let { append(it.stackTraceToString().prependIndent("  ")).append('\n') }
        }
        val line = sanitize(text).toByteArray().let { if (it.size > maxBytes) it.copyOf(maxBytes.toInt()) else it }
        folder.mkdirs()
        if (current.length() + line.size > maxBytes) {
            previous.delete()
            current.renameTo(previous)
        }
        current.appendBytes(line)
    }

    @Synchronized
    fun read(): String = listOf(previous, current).filter { it.exists() }.joinToString("") { it.readText() }
}
