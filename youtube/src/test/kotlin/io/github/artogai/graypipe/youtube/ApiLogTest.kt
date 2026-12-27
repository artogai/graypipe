package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*
import kotlinx.coroutines.*

class ApiLogTest {
    private val lines = mutableListOf<String>()
    private val previous = Diagnostics.sink

    @BeforeTest fun capture() { Diagnostics.sink = Diagnostics.Sink { level, area, message, _ -> if (area == "http") lines += "${level.mark} $message" } }
    @AfterTest fun restore() { Diagnostics.sink = previous }

    private fun video(upcoming: Boolean) =
        SearchVideo(VideoId("abcdefghijk"), "Title", null, null, null, null, false, null, upcoming)

    private fun line(block: suspend () -> Unit): String {
        lines.clear()
        runBlocking { withContext(LogLabel("job=f1 ch=2")) { runCatching { block() } } }
        return lines.single().replace(Regex(" ms=\\d+"), " ms=N")
    }

    @Test
    fun tellsWhatTheAnswerHeld() {
        assertEquals("I job=f1 ch=2 browse tab=live status=200 ms=N kb=2 items=2 upcoming=1", line {
            logged("browse tab=live") { it.status = 200; it.chars = 1500; it.found(listOf(video(true), video(false))) }
        })
    }

    @Test
    fun namesTheReasonOfAFailure() {
        assertEquals("W job=f1 ch=2 rss status=404 failed=status ms=N", line {
            logged("rss", onlyFailures = true) { it.status = 404; throw SearchFailure(SearchProblem.NETWORK) }
        })
        assertEquals("W job=f1 ch=2 browse failed=timeout ms=N", line {
            withTimeout(20) { logged("browse") { delay(5_000) } }
        })
        assertEquals("W job=f1 ch=2 browse status=200 failed=format ms=N", line {
            logged("browse") { it.status = 200; error("Unexpected token") }
        })
        assertEquals("W job=f1 ch=2 browse failed=rateLimit ms=N", line {
            logged("browse") { throw java.io.IOException("wrapped", ApiRateLimit()) }
        })
        assertEquals("W job=f1 ch=2 browse failed=UnknownHostException ms=N", line {
            logged("browse") { throw java.net.UnknownHostException("www.youtube.com") }
        })
    }

    @Test
    fun frequentRequestsLogNeitherSuccessNorCancellation() {
        runBlocking {
            val typing = launch(start = CoroutineStart.UNDISPATCHED) { logged("suggestions", onlyFailures = true) { delay(5_000) } }
            typing.cancelAndJoin()
        }
        runBlocking { logged("rss", onlyFailures = true) { it.status = 200 } }
        assertTrue(lines.isEmpty())
    }
}
