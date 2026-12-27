package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeLocale
import io.github.artogai.graypipe.core.*
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.readBuffer
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.readByteArray
import kotlinx.serialization.json.*

internal val ChannelTab.browseParams: String get() = when (this) {
    ChannelTab.VIDEOS -> "EgZ2aWRlb3PyBgQKAjoA"
    ChannelTab.LIVE -> "EgdzdHJlYW1z8gYECgJ6AA%3D%3D"
    ChannelTab.SHORTS -> "EgZzaG9ydHPyBgUKA5oBAA%3D%3D"
    ChannelTab.PLAYLISTS -> "EglwbGF5bGlzdHPyBgQKAkIA"
}

/** The chosen language, or the one of the device at this moment. */
internal val SearchRegion.hl get() = language ?: Locale.getDefault().language.ifBlank { "en" }

internal class YouTubeSearch(
    private val http: HttpClient,
    private val policy: ApiPolicy,
    private val region: () -> SearchRegion = { SearchRegion() },
) : SearchProvider, CommentProvider {
    private val web = InnerTube(http)
    private val pages = Mutex()
    // Read the device locale on each request, so an unset choice follows system changes.
    private fun locale() = Locale.getDefault().let { device ->
        val chosen = region()
        YouTubeLocale(chosen.country ?: device.country.ifBlank { "US" }, chosen.hl)
    }

    fun close() = web.close()

    override suspend fun suggestions(query: String): List<String> {
        if (query.isBlank() || looksLikeLink(query) || query.length > 200) return emptyList()
        return request(3500) { logged("suggestions", onlyFailures = true) { note ->
            val locale = locale()
            http.prepareGet("https://suggestqueries-clients6.youtube.com/complete/search") {
                parameter("client", "youtube")
                parameter("ds", "yt")
                parameter("xhr", "t")
                // Otherwise autocomplete may return ISO-8859-1 with numeric HTML references.
                parameter("ie", "UTF-8")
                parameter("oe", "UTF-8")
                parameter("hl", locale.hl)
                parameter("gl", locale.gl)
                parameter("q", query)
            }.execute {
                note.status = it.status.value
                if (it.status.value != 200) throw SearchFailure(SearchProblem.NETWORK)
                val data = it.bodyAsChannel().readBuffer(65537L).readByteArray()
                if (data.size > 65536) throw SearchFailure(SearchProblem.FORMAT)
                parseSuggestions(data.decodeToString())
            }
        } }
    }

    override suspend fun page(feed: Feed, continuation: String?) = request(15000) {
        pages.withLock {
            web.locale = locale()
            val client = YouTubeClient.WEB
            val asked = when (feed) {
                is Feed.Query -> "search filter=${feed.filter.name.lowercase()}"
                is Feed.Uploads -> "browse tab=${(feed.tab ?: ChannelTab.VIDEOS).name.lowercase()}"
                is Feed.Contents -> "browse playlist"
            } + if (continuation != null) " more=true" else ""
            val page = logged(asked) { note ->
                val response = when (feed) {
                    is Feed.Query -> web.search(
                        client, query = feed.text.takeIf { continuation == null },
                        params = if (continuation != null) null else when (feed.filter) {
                            SearchFilter.ALL -> "8AEB"
                            SearchFilter.VIDEOS -> "EgIQAfABAQ%3D%3D"
                            SearchFilter.CHANNELS -> "EgIQAvABAQ%3D%3D"
                        },
                        continuation = continuation, setLogin = false,
                    )
                    is Feed.Uploads -> web.browse(
                        client, browseId = feed.channel.id.takeIf { continuation == null },
                        params = (feed.tab ?: ChannelTab.VIDEOS).browseParams.takeIf { continuation == null },
                        continuation = continuation, setLogin = false,
                    )
                    is Feed.Contents -> web.browse(
                        client, browseId = ("VL" + feed.playlist.id).takeIf { continuation == null },
                        continuation = continuation, setLogin = false,
                    )
                }
                val body = note.body(response)
                (if (feed is Feed.Contents) parsePlaylist(body) else parseSearch(body, feed)).also { note.found(it.items) }
            }
            val first = page.channelTabs?.firstOrNull()
            // A Videos request may return only the menu and an unrelated Home shelf.
            if (feed is Feed.Uploads && feed.tab == null && continuation == null &&
                first != null && first != ChannelTab.VIDEOS && page.items.isEmpty() && page.next == null) {
                logged("browse tab=${first.name.lowercase()} fallback=true") { note ->
                    val body = note.body(web.browse(client, browseId = feed.channel.id, params = first.browseParams, setLogin = false))
                    parseSearch(body, feed.copy(tab = first)).copy(channelTabs = page.channelTabs)
                        .also { note.found(it.items) }
                }
            } else page
        }
    }

    // InnerTubeX has no call for this. NewPipe finds the ID in the same way.
    override suspend fun channelId(name: String): String? = request(5000) {
        val locale = locale()
        logged("resolve channel") { note ->
            val client = YouTubeClient.WEB
            val response = http.post("https://www.youtube.com/youtubei/v1/navigation/resolve_url?prettyPrint=false") {
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject {
                    putJsonObject("context") { putJsonObject("client") {
                        put("clientName", client.clientName)
                        put("clientVersion", client.clientVersion)
                        put("hl", locale.hl)
                        put("gl", locale.gl)
                    } }
                    put("url", YouTubeLink.channelUrl(name))
                })
            }
            note.status = response.status.value
            // No such channel.
            if (response.status.value == 404) "" else parseChannelId(note.body(response)).orEmpty()
        }
    }.ifEmpty { null }

    // Comment pages are watch page continuations. The cursor carries the video and sort order.
    override suspend fun comments(cursor: String) = request(15000) {
        pages.withLock {
            web.locale = locale()
            logged("next comments") { note ->
                parseComments(note.body(web.next(YouTubeClient.WEB, continuation = cursor)))
                    .also { note.found = " items=${it.comments.size}" }
            }
        }
    }

    private suspend fun <T : Any> request(timeout: Long, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        if (policy.limited()) throw SearchFailure(SearchProblem.RATE_LIMIT)
        try {
            withTimeoutOrNull(timeout) { block() } ?: throw SearchFailure(SearchProblem.NETWORK)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw when {
                policy.limited() -> SearchFailure(SearchProblem.RATE_LIMIT)
                e is SearchFailure -> e
                e is IllegalArgumentException -> {
                    Diagnostics.warnOnce("search", "Unreadable response", e)
                    SearchFailure(SearchProblem.FORMAT)
                }
                else -> SearchFailure(SearchProblem.NETWORK)
            }
        }
    }
}

internal fun parseSuggestions(body: String): List<String> =
    (Json.parseToJsonElement(body).jsonArray.getOrNull(1) as? JsonArray).orEmpty().mapNotNull {
        ((it as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
    }.distinct().take(10)
