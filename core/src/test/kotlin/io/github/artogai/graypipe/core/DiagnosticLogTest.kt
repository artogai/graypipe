package io.github.artogai.graypipe.core

import java.io.File
import kotlin.test.*
import org.junit.jupiter.api.io.TempDir

class DiagnosticLogTest {
    @TempDir lateinit var folder: File

    // Signed media links carry tokens in the query. Paths and hosts stay useful for diagnosis.
    @Test
    fun dropsQueriesAndFragmentsFromLinks() {
        val line = sanitize("HTTP 403 for https://rr1.googlevideo.com/videoplayback?sig=SECRET&ip=1.2.3.4 then http://x.test/a#t=1")
        assertEquals("HTTP 403 for https://rr1.googlevideo.com/videoplayback?… then http://x.test/a#…", line)
    }

    @Test
    fun keepsTwoFilesWithinTheSizeLimit() {
        val log = DiagnosticLog(folder, maxBytes = 1_000, clock = { 0 })
        repeat(100) { log.write("feed", "line $it ${"x".repeat(40)}") }
        val files = folder.listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(listOf("diagnostics.1.log", "diagnostics.log"), files)
        assertTrue(folder.listFiles()!!.all { it.length() <= 1_000 })
        val text = log.read()
        assertTrue("line 99" in text)
        assertTrue(text.indexOf("line 98") < text.indexOf("line 99"))
    }
}
