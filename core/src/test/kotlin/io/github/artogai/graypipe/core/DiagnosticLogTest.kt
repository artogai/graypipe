package io.github.artogai.graypipe.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import kotlin.test.*
import kotlinx.coroutines.*
import org.junit.jupiter.api.io.TempDir

class DiagnosticLogTest {
    @TempDir lateinit var folder: File

    // Signed media links carry tokens in the query, HLS links also in the path. Hosts stay useful for diagnosis.
    @Test
    fun keepsOnlyTheHostOfLinks() {
        val line = sanitize("HTTP 403 for https://rr1.googlevideo.com/videoplayback?sig=SECRET&ip=1.2.3.4 then http://x.test/a#t=1, " +
            "https://manifest.googlevideo.com/api/manifest/hls/ip/1.2.3.4/id/abc/sig/SECRET/file.m3u8 or https://x.test")
        assertEquals("HTTP 403 for https://rr1.googlevideo.com/… then http://x.test/… " +
            "https://manifest.googlevideo.com/… or https://x.test", line)
    }

    @Test
    fun dropsQuotedResponsesButKeepsTheStack() {
        val error = IllegalArgumentException("Unexpected token at offset 5\nJSON input: .....{\"title\":\n\"Private title\"}.....")
        val text = sanitize("feed Unreadable\n" + error.stackTraceToString())
        assertFalse("title" in text.lowercase(), text)
        assertTrue("Unexpected token at offset 5" in text && "\tat " in text, text)
    }

    private var now = Instant.parse("2026-12-27T23:59:00Z").toEpochMilli()
    private fun log(maxBytes: Long = 1_000_000, partBytes: Long = 1_000) =
        DiagnosticLog(folder, maxBytes = maxBytes, partBytes = partBytes, clock = { now })
    private fun names() = folder.list().orEmpty().sorted()
    private fun DiagnosticLog.text() = ByteArrayOutputStream().also(::export).toString()

    @Test
    fun keepsThirtyDaysInDailyFiles() {
        val log = log()
        log.write(LogLevel.INFO, "feed", "first day")
        now += 2 * MINUTE
        log.write(LogLevel.INFO, "feed", "second day")
        assertEquals(listOf("2026-12-27-000.log", "2026-12-28-000.log"), names())
        now += 29 * DAY
        log.write(LogLevel.INFO, "feed", "still kept")
        assertEquals(3, names().size)
        now += DAY
        log.write(LogLevel.INFO, "feed", "a month later")
        assertEquals(listOf("2026-12-28-000.log", "2027-01-26-000.log", "2027-01-27-000.log"), names())
        assertEquals(listOf("second day", "still kept", "a month later"),
            log.text().trim().lines().map { it.substringAfter("feed ") })
    }

    // A failure that repeats all day must not fill the phone. The newest lines matter most.
    @Test
    fun dropsTheOldestPartsAboveTheSizeLimit() {
        val log = log(maxBytes = 5_000)
        repeat(300) { log.write(LogLevel.INFO, "feed", "line $it ${"x".repeat(40)}") }
        assertTrue(folder.listFiles()!!.all { it.length() <= 1_000 })
        assertTrue(folder.listFiles()!!.sumOf { it.length() } <= 5_000)
        val lines = log.text().trim().lines().map { it.substringAfter("line ").substringBefore(' ').toInt() }
        assertEquals((lines.first()..299).toList(), lines)
    }

    // One search such as " [WE] " must find every problem in an exported file.
    @Test
    fun eachLineTellsItsLevel() {
        val log = log()
        log.write(LogLevel.INFO, "feed", "fine")
        log.write(LogLevel.WARN, "http", "rss failed=timeout")
        log.write(LogLevel.ERROR, "crash", "Uncaught")
        assertEquals(listOf("I feed fine", "W http rss failed=timeout", "E crash Uncaught"),
            log.text().trim().lines().map { it.substringAfter("Z ") })
    }

    @Test
    fun continuesTodaysFileAfterARestart() {
        log().write(LogLevel.INFO, "app", "one")
        log().write(LogLevel.INFO, "app", "two")
        assertEquals(listOf("2026-12-27-000.log"), names())
        assertEquals(2, log().text().trim().lines().size)
    }

    // Version 0.1.0 kept two files without a date. An update must not lose them.
    @Test
    fun adoptsTheFilesOfTheFirstRelease() {
        File(folder, "diagnostics.1.log").apply { writeText("oldest\n"); setLastModified(now) }
        File(folder, "diagnostics.log").apply { writeText("older\n"); setLastModified(now) }
        val log = log()
        log.write(LogLevel.INFO, "app", "new")
        val lines = log.text().trim().lines()
        assertEquals(listOf("oldest", "older"), lines.take(2))
        assertTrue(lines.last().endsWith("app new"))
    }

    @Test
    fun labelReachesNestedWork() = runBlocking {
        assertEquals("plain", labelled("plain"))
        withContext(LogLabel("job=f1 ch=3") + Dispatchers.IO) {
            withTimeout(1_000) { assertEquals("job=f1 ch=3 browse", labelled("browse")) }
        }
    }
}
