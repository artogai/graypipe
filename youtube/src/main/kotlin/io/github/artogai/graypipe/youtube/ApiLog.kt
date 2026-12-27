package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** Thrown for HTTP 429, so the log can tell it from other network errors. */
internal class RateLimited : IOException("API rate limited")

/** What one API request returned, filled in while it runs. */
internal class ApiNote {
    var status: Int? = null
    var chars: Int? = null
    var found = ""

    /** The body of a successful response. */
    suspend fun body(response: HttpResponse): String {
        status = response.status.value
        if (response.status.value != 200) throw SearchFailure(SearchProblem.NETWORK)
        return response.bodyAsText().also { chars = it.length }
    }

    // A readable page without items on a channel that has some means the format changed.
    fun found(items: List<SearchItem>) {
        val upcoming = items.count { (it as? SearchVideo)?.upcoming == true }
        found = " items=${items.size}" + if (upcoming > 0) " upcoming=$upcoming" else ""
    }
}

/**
 * Log one request on a single line: what was asked, the answer, its size and what it held. Wrap our own
 * calls, not the HTTP client: the job label did not reach requests that InnerTubeX makes itself.
 * [request] must not contain IDs, titles or search text. [onlyFailures] is for frequent requests; typing
 * also cancels suggestions all the time, so it skips cancelled ones.
 */
internal suspend fun <T> logged(request: String, onlyFailures: Boolean = false, block: suspend (ApiNote) -> T): T {
    val note = ApiNote()
    val started = TimeSource.Monotonic.markNow()
    var failed: String? = null
    try {
        return block(note)
    } catch (e: Throwable) {
        failed = failure(e, note)
        throw e
    } finally {
        val problem = failed != null && failed != "cancelled"
        if (!onlyFailures || problem) Diagnostics.log(if (problem) LogLevel.WARN else LogLevel.INFO, "http", labelled(request +
            (note.status?.let { " status=$it" } ?: "") + (failed?.let { " failed=$it" } ?: "") +
            " ms=${started.elapsedNow().inWholeMilliseconds}" +
            (note.chars?.let { " kb=${(it + 1023) / 1024}" } ?: "") + note.found))
    }
}

private fun failure(error: Throwable, note: ApiNote): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    return when {
        causes.any { it is RateLimited } -> "rateLimit"
        causes.any { it is TimeoutCancellationException || it is SocketTimeoutException ||
            it is io.ktor.client.plugins.HttpRequestTimeoutException ||
            it is io.ktor.client.network.sockets.ConnectTimeoutException } -> "timeout"
        error is CancellationException -> "cancelled"
        note.status != null && note.status != 200 -> "status"
        error is IllegalArgumentException || error is IllegalStateException || error is org.xml.sax.SAXException -> "format"
        else -> error::class.java.simpleName
    }
}
