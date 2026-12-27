package io.github.artogai.graypipe.core

import java.io.File
import java.io.OutputStream
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/**
 * Process-wide diagnostics. The app installs a sink that writes logcat and a small file.
 * Never pass video or channel IDs, titles, headers or signed links.
 */
/** [ERROR] is what the viewer saw go wrong, [WARN] a problem the app handled itself, [INFO] the normal course. */
enum class LogLevel(val mark: Char) { INFO('I'), WARN('W'), ERROR('E') }

object Diagnostics {
    fun interface Sink {
        fun write(level: LogLevel, area: String, message: String, error: Throwable?)
    }

    @Volatile var sink = Sink { _, _, _, _ -> }

    fun log(level: LogLevel, area: String, message: String) = sink.write(level, area, message, null)

    fun info(area: String, message: String) = log(LogLevel.INFO, area, message)

    fun warn(area: String, message: String, error: Throwable? = null) = sink.write(LogLevel.WARN, area, message, error)

    fun error(area: String, message: String, error: Throwable? = null) = sink.write(LogLevel.ERROR, area, message, error)

    // Report a recurring problem with its stack once per process, then by type only.
    private val reported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun warnOnce(area: String, message: String, error: Throwable) {
        val first = reported.add("$area:$message:${error::class.java.name}")
        warn(area, "$message: ${error::class.java.simpleName}", error.takeIf { first })
    }
}

private val query = Regex("""(https?://[^\s?#"'<>]+)([?#])[^\s"'<>]*""")

// The JSON parser quotes the response in its message, which can hold titles and IDs.
private val quoted = Regex("""JSON input:[\s\S]*?(?=\n\s*(?:at |Caused by:|\.\.\. \d)|$)""")

/**
 * Keep scheme, host and path of links. Queries and fragments may hold signatures or positions.
 * Drop quoted responses.
 */
fun sanitize(text: String) = quoted.replace(query.replace(text) { "${it.groupValues[1]}${it.groupValues[2]}…" }, "JSON input: …")

/**
 * Labels every line one job writes, such as "job=fk3x9a ch=37". It travels with the coroutine through
 * all levels, like a logging MDC, so one search in the file shows the whole job.
 */
class LogLabel(val text: String) : AbstractCoroutineContextElement(LogLabel) {
    companion object Key : CoroutineContext.Key<LogLabel> {
        /** Random, because a counter would start over with each process and repeat within the kept days. */
        fun job(kind: Char) = "job=$kind" + List(5) { "0123456789abcdefghijklmnopqrstuvwxyz".random() }.joinToString("")
    }
}

/** Put the current job's label, if any, before [message]. */
suspend fun labelled(message: String) =
    currentCoroutineContext()[LogLabel]?.let { "${it.text} $message" } ?: message

/**
 * Plain-text files by UTC day, kept for [keepDays] and at most [maxBytes] together. A day continues in a
 * new part after [partBytes], so removing the oldest file never costs much.
 */
class DiagnosticLog(
    private val folder: File,
    private val keepDays: Long = 30,
    private val maxBytes: Long = 20L * 1024 * 1024,
    private val partBytes: Long = 1024 * 1024,
    private val clock: () -> Long,
) {
    private var current: File? = null

    private fun day(time: Long) = Instant.ofEpochMilli(time).toString().take(10)
    private fun name(day: String, part: Int) = "$day-${part.toString().padStart(3, '0')}.log"
    private fun files() = folder.listFiles().orEmpty().filter { dated.matches(it.name) }.sortedBy { it.name }

    @Synchronized
    fun write(level: LogLevel, area: String, message: String, error: Throwable? = null) {
        val now = clock()
        val text = buildString {
            append(Instant.ofEpochMilli(now)).append(' ').append(level.mark).append(' ').append(area).append(' ').append(message).append('\n')
            error?.let { append(it.stackTraceToString().prependIndent("  ")).append('\n') }
        }
        val line = sanitize(text).toByteArray().let { if (it.size > partBytes) it.copyOf(partBytes.toInt()) else it }
        val file = current?.takeIf { it.name.startsWith(day(now)) && it.length() + line.size <= partBytes }
            ?: next(day(now), line.size).also { current = it }
        file.appendBytes(line)
    }

    /** Continue today's last file after a restart, or start a new one and drop what is too old or too much. */
    private fun next(today: String, size: Int): File {
        folder.mkdirs()
        adoptOldFiles()
        val last = files().lastOrNull { it.name.startsWith(today) }
        if (last != null && last.length() + size <= partBytes) return last
        val part = if (last == null) 0 else last.name.substring(11, 14).toInt() + 1
        val oldest = day(clock() - keepDays * DAY)
        val kept = files().filter { it.name.take(10) >= oldest || !it.delete() }.toMutableList()
        while (kept.isNotEmpty() && kept.sumOf { it.length() } + partBytes > maxBytes) kept.removeAt(0).delete()
        return File(folder, name(today, part))
    }

    // Version 0.1.0 kept two rotating files without a date.
    private fun adoptOldFiles() {
        for (old in listOf("diagnostics.1.log", "diagnostics.log").map { File(folder, it) }.filter { it.exists() }) {
            val day = day(old.lastModified())
            val part = generateSequence(0) { it + 1 }.first { !File(folder, name(day, it)).exists() }
            old.renameTo(File(folder, name(day, part)))
        }
    }

    /** Copy everything kept, oldest first. */
    @Synchronized
    fun export(out: OutputStream) {
        adoptOldFiles()
        files().forEach { file -> file.inputStream().use { it.copyTo(out) } }
    }

    private companion object {
        val dated = Regex("""\d{4}-\d\d-\d\d-\d{3}\.log""")
    }
}
