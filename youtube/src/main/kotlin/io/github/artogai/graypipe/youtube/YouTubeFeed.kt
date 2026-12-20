package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeLocale
import io.github.artogai.graypipe.core.*
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.utils.io.readBuffer
import java.io.StringReader
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.io.readByteArray
import org.w3c.dom.Element
import org.xml.sax.InputSource

internal val youtubeChannelId = Regex("UC[A-Za-z0-9_-]{22}")

/**
 * Weekly reconciliation per channel, spread over two days by channel ID. Channels imported together
 * would otherwise browse together on every seventh day.
 */
internal fun reconcileEvery(channelId: String): Long {
    // Mix the hash: IDs that differ in one character have nearly equal String hashes.
    var h = channelId.hashCode().toLong()
    h = (h xor (h ushr 33)) * -49064778989728563L
    h = (h xor (h ushr 33)) * -4265267296055464877L
    return 6 * DAY + Math.floorMod(h xor (h ushr 33), 2 * DAY)
}

internal class YouTubeFeed(
    private val http: HttpClient,
    private val policy: ApiPolicy,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : ChannelSource {
    private val web = InnerTube(http).apply { locale = YouTubeLocale("US", "en") }
    // Atom feeds are static files. Browse is the API, so space its calls even across parallel checks.
    private val browseGate = kotlinx.coroutines.sync.Mutex()
    private var nextBrowse = 0L

    private suspend fun paceBrowse() = browseGate.withLock {
        val wait = nextBrowse - clock()
        if (wait > 0) pause(wait)
        nextBrowse = clock() + kotlin.random.Random.nextLong(1500, 3001)
    }
    override fun rateLimitUntil() = policy.rateLimitUntil()
    fun close() = web.close()

    private suspend fun <T> fetch(block: suspend () -> T): T {
        if (policy.limited()) throw SearchFailure(SearchProblem.RATE_LIMIT)
        return try {
            withTimeout(8_000) { block() }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (policy.limited()) throw SearchFailure(SearchProblem.RATE_LIMIT)
            throw when (e) {
                is SearchFailure -> e
                // Parsing failures mean the format changed, not that the network failed.
                is IllegalArgumentException, is IllegalStateException, is org.xml.sax.SAXException -> {
                    Diagnostics.warnOnce("feed", "Unreadable feed response", e)
                    SearchFailure(SearchProblem.FORMAT)
                }
                else -> SearchFailure(SearchProblem.NETWORK)
            }
        }
    }

    override suspend fun load(subscription: Subscription, seed: List<SearchVideo>): ChannelUpdate =
        withContext(Dispatchers.IO) {
            val channel = subscription.channel
            require(youtubeChannelId.matches(channel.id))
            val now = clock()
            val initialLimit = rateLimitUntil()
            var atom = AtomStatus.OK
            val rss = try {
                fetch {
                    http.prepareGet("https://www.youtube.com/feeds/videos.xml") {
                        parameter("channel_id", channel.id)
                    }.execute { response ->
                        if (response.status.value != 200) throw SearchFailure(SearchProblem.NETWORK)
                        val bytes = response.bodyAsChannel().readBuffer(1_000_001L).readByteArray()
                        require(bytes.size <= 1_000_000)
                        parseFeed(bytes.decodeToString(), channel)
                    }
                }
            } catch (e: SearchFailure) {
                if (e.problem == SearchProblem.RATE_LIMIT) throw e
                atom = if (e.problem == SearchProblem.FORMAT) AtomStatus.REJECTED else AtomStatus.MISSING
                null
            }
            // Atom lists scheduled streams and premieres among uploads, with no views. The Videos tab
            // omits them, so add an unwatched entry only when that tab confirms it as an upload.
            // Without the tab, leave a saved copy alone: Atom views lag, so a confirmed upload may still show 0.
            val unwatched = rss?.videos.orEmpty().filter { it.video.detail == "0 views" }.map { it.video.id }.toSet()
            fun atomOnly(update: ChannelUpdate) = update.copy(videos = update.videos.filter { it.video.id !in unwatched })
            if (rateLimitUntil() > initialLimit) {
                return@withContext rss?.let(::atomOnly) ?: throw SearchFailure(SearchProblem.RATE_LIMIT)
            }
            val author = rss?.channel ?: channel
            // An unwatched entry asks for the Videos tab once. Repeating it would browse on every pass
            // while a stream waits to start.
            val changed = rss == null || rss.videos.any {
                it.published > subscription.latest && (it.video.id !in unwatched || it.published > subscription.reconciled)
            }
            if (rss != null && !changed && now - subscription.reconciled < reconcileEvery(channel.id)) {
                return@withContext atomOnly(rss)
            }
            val seeded = if (author.image == null) emptyList() else datedUploads(seed, now)
            val page = if (seeded.isNotEmpty() && rss != null) {
                ChannelUpdate(author, seeded, true, atom)
            } else try {
                paceBrowse()
                fetch {
                    val response = web.browse(YouTubeClient.WEB, browseId = author.id, params = ChannelTab.VIDEOS.browseParams)
                    if (response.status.value != 200) throw SearchFailure(SearchProblem.NETWORK)
                    val body = response.bodyAsText()
                    val owner = channelMetadata(body, author)
                    val videos = parseSearch(body, Feed.Uploads(owner, ChannelTab.VIDEOS)).items.filterIsInstance<SearchVideo>()
                    ChannelUpdate(owner, datedUploads(videos, now), true, atom)
                }
            } catch (e: SearchFailure) {
                if (rss == null) throw e
                return@withContext atomOnly(rss)
            }
            val exact = rss?.videos.orEmpty().associateBy { it.video.id }
            val known = seed.associateBy { it.id }
            val merged = page.videos.map { item ->
                val match = exact[item.video.id]
                if (match == null) item else Publication(item.video, match.published)
            }
            val listed = page.videos.map { it.video.id }.toSet()
            val additional = exact.values.filter { it.video.id !in unwatched }
                .map { it.copy(video = known[it.video.id] ?: it.video) }
            ChannelUpdate(page.channel, (merged + additional).distinctBy { it.video.id }, true, atom,
                withdrawn = (unwatched - listed).toList())
        }
}

private val relativeTime = Regex("""(\d+) (second|minute|hour|day|week|month|year)s? ago""")
private val units = mapOf("second" to 1000L, "minute" to MINUTE, "hour" to 60 * MINUTE, "day" to DAY,
    "week" to 7 * DAY, "month" to 30 * DAY, "year" to 365 * DAY)

// Browse has rounded ages. Preserve order within ties and let Atom timestamps supersede estimates.
internal fun datedUploads(rows: List<SearchVideo>, now: Long) = rows.mapIndexedNotNull { index, video ->
    val age = relativeTime.find(video.detail.orEmpty())?.destructured
    val time = if (age == null) {
        if (!video.live) return@mapIndexedNotNull null
        now
    } else now - age.component1().toLong().coerceAtMost(100_000) * units.getValue(age.component2())
    Publication(video, time - index, exact = false)
}

// Instant.parse accepts "+00:00" only from JDK 12. Older Android releases accept just "Z".
private fun atomTime(text: String) = try {
    OffsetDateTime.parse(text).toInstant().toEpochMilli()
} catch (_: DateTimeParseException) {
    null
}

private fun Element.child(name: String) = getElementsByTagName(name).item(0) as? Element
private fun Element.value(name: String) = child(name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

internal fun parseFeed(xml: String, channel: Channel): ChannelUpdate {
    require(!xml.contains("<!DOCTYPE", ignoreCase = true))
    val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(InputSource(StringReader(xml))).documentElement
    // The feed header omits the "UC" prefix. Accept both forms everywhere in case entries follow.
    fun owns(id: String?) = id == channel.id || "UC$id" == channel.id
    require(root.tagName == "feed" && owns(root.value("yt:channelId")))
    val author = channel.copy(title = root.child("author")?.value("name") ?: channel.title)
    val entries = root.getElementsByTagName("entry")
    val items = (0 until entries.length).mapNotNull { i ->
        val entry = entries.item(i) as Element
        val id = entry.value("yt:videoId") ?: return@mapNotNull null
        if (!Regex("[A-Za-z0-9_-]{11}").matches(id) || !owns(entry.value("yt:channelId"))) return@mapNotNull null
        val link = entry.child("link")?.getAttribute("href").orEmpty()
        if ("/shorts/" in link) return@mapNotNull null
        val date = entry.value("published") ?: return@mapNotNull null
        val title = entry.value("title") ?: return@mapNotNull null
        val views = entry.child("media:statistics")?.getAttribute("views")?.toLongOrNull()
        val video = SearchVideo(VideoId(id), title, "https://i.ytimg.com/vi/$id/mqdefault.jpg",
            author.title, author, null, false, views?.let { "$it views" })
        Publication(video, atomTime(date) ?: return@mapNotNull null)
    }
    return ChannelUpdate(author, items, false)
}
