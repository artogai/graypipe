package io.github.artogai.graypipe.youtube

import kotlin.random.Random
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
    private val timeout: Long = 8_000,
    private val region: () -> SearchRegion = { SearchRegion() },
) : ChannelSource {
    private val web = InnerTube(http)
    // Atom feeds are static files. Browse is the API, so space its calls even across parallel checks.
    private val browseGate = kotlinx.coroutines.sync.Mutex()
    private var nextBrowse = 0L
    private var browses = 0

    private suspend fun paceBrowse() = browseGate.withLock {
        val wait = nextBrowse - clock()
        if (wait > 0) pause(wait)
        // NewPipe takes the same long pause after 50 channels, with no spacing between them.
        nextBrowse = clock() + if (++browses % 50 == 0) Random.nextLong(6000, 12001) else Random.nextLong(500, 1001)
    }
    override fun rateLimitUntil() = policy.rateLimitUntil()
    fun close() = web.close()

    private suspend fun <T> fetch(block: suspend () -> T): T {
        if (policy.limited()) throw SearchFailure(SearchProblem.RATE_LIMIT)
        return try {
            withTimeout(timeout) { block() }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (policy.limited()) throw SearchFailure(SearchProblem.RATE_LIMIT)
            throw when (e) {
                is SearchFailure -> e
                // An IllegalStateException too, but it says nothing about the format.
                is TimeoutCancellationException -> SearchFailure(SearchProblem.NETWORK)
                // Parsing failures mean the format changed, not that the network failed.
                is IllegalArgumentException, is IllegalStateException, is org.xml.sax.SAXException -> {
                    Diagnostics.warnOnce("feed", "Unreadable feed response", e)
                    SearchFailure(SearchProblem.FORMAT)
                }
                else -> SearchFailure(SearchProblem.NETWORK)
            }
        }
    }

    private suspend fun browse(channel: Channel, tab: ChannelTab): Pair<Channel, List<SearchVideo>> {
        paceBrowse()
        return fetch {
            // The language of the channel page, so a video has one title in both.
            web.locale = YouTubeLocale("US", if (region().russian) "ru" else "en")
            logged("browse tab=${tab.name.lowercase()}") { note ->
                val body = note.body(web.browse(YouTubeClient.WEB, browseId = channel.id, params = tab.browseParams))
                val owner = channelMetadata(body, channel)
                val items = parseSearch(body, Feed.Uploads(owner, tab)).items.also(note::found)
                owner to items.filterIsInstance<SearchVideo>()
            }
        }
    }

    /**
     * Atom only signals a change. It lists announcements and finished streams like any upload, so a new
     * entry needs a channel tab to confirm it: Videos first, then Live. Announcements are marked there.
     * Atom omits videos for members, so one that opens to everyone arrives as a new entry.
     */
    override suspend fun load(subscription: Subscription, seed: List<SearchVideo>, confirmed: Set<VideoId>): ChannelUpdate =
        withContext(Dispatchers.IO) {
            val channel = subscription.channel
            require(youtubeChannelId.matches(channel.id))
            val now = clock()
            val initialLimit = rateLimitUntil()
            var atom = AtomStatus.OK
            val rss = try {
                fetch {
                    // One per channel in every pass. The channel and pass lines cover the successful ones.
                    logged("rss", onlyFailures = true) { note ->
                        http.prepareGet("https://www.youtube.com/feeds/videos.xml") {
                            parameter("channel_id", channel.id)
                        }.execute { response ->
                            note.status = response.status.value
                            if (response.status.value != 200) throw SearchFailure(SearchProblem.NETWORK)
                            val bytes = response.bodyAsChannel().readBuffer(1_000_001L).readByteArray()
                            require(bytes.size <= 1_000_000)
                            parseFeed(bytes.decodeToString(), channel)
                        }
                    }
                }
            } catch (e: SearchFailure) {
                if (e.problem == SearchProblem.RATE_LIMIT) throw e
                atom = if (e.problem == SearchProblem.FORMAT) AtomStatus.REJECTED else AtomStatus.MISSING
                null
            }
            val entries = rss?.videos.orEmpty()
            // Storage drops old videos, so they would look new on every pass.
            val unknown = entries.filter { it.video.id !in confirmed && it.published >= now - FEED_RETENTION }
            fun confirmedOnly(update: ChannelUpdate) = update.copy(
                videos = entries.filter { it.video.id in confirmed }, partial = unknown.isNotEmpty(),
                new = unknown.size, atom = atom)
            if (rateLimitUntil() > initialLimit) {
                return@withContext rss?.let(::confirmedOnly) ?: throw SearchFailure(SearchProblem.RATE_LIMIT)
            }
            if (rss != null && unknown.isEmpty() && now - subscription.reconciled < reconcileEvery(channel.id)) {
                return@withContext confirmedOnly(rss)
            }
            val author = rss?.channel ?: channel
            val seeded = rss != null && author.image != null && datedUploads(seed, now).isNotEmpty()
            val (owner, uploads) = if (seeded) author to seed else try {
                browse(author, ChannelTab.VIDEOS)
            } catch (e: SearchFailure) {
                return@withContext confirmedOnly(rss ?: throw e).copy(tabs = setOf(ChannelTab.VIDEOS))
            }
            val listed = uploads.associateBy { it.id }
            val missing = unknown.any { it.video.id !in listed }
            val streams = if (!missing) emptyMap() else try {
                browse(owner, ChannelTab.LIVE).second.associateBy { it.id }
            } catch (_: SearchFailure) {
                null
            }
            // Atom has the exact time. From the Live tab take the title and what Atom lacks.
            val current = entries.mapNotNull { entry ->
                val id = entry.video.id
                val upload = listed[id]
                val stream = streams?.get(id)
                when {
                    upload != null -> entry.copy(video = upload, fromTab = true).takeUnless { upload.locked }
                    id in confirmed -> entry
                    stream == null || stream.locked -> null
                    else -> entry.copy(video = entry.video.copy(title = stream.title, duration = stream.duration, live = stream.live),
                        fromTab = true)
                }
            }
            val dated = entries.map { it.video.id }.toSet()
            val older = datedUploads(uploads.filter { !it.locked && it.id !in dated }, now)
            val shown = current.map { it.video.id }.toSet()
            ChannelUpdate(owner, (current + older).distinctBy { it.video.id }, streams != null, atom,
                withdrawn = (if (streams == null) emptyList() else unknown.map { it.video.id }.filter { it !in shown }) +
                    // Earlier versions saved these.
                    (uploads + streams?.values.orEmpty()).filter { it.members }.map { it.id },
                partial = streams == null,
                tabs = setOfNotNull(ChannelTab.VIDEOS.takeUnless { seeded }, ChannelTab.LIVE.takeIf { missing }),
                new = unknown.size, added = unknown.count { it.video.id in shown },
                upcoming = unknown.count { (listed[it.video.id] ?: streams?.get(it.video.id))?.upcoming == true })
        }
}

private val relativeTime = Regex("""(\d+)\s(second|minute|hour|day|week|month|year)s? ago|""" +
    """(\d+)[\s\u00a0](секунд|минут|час|день|дн|недел|месяц|год|лет)[а-я]*[\s\u00a0]назад""")
private val units = mapOf("second" to 1000L, "minute" to MINUTE, "hour" to 60 * MINUTE, "day" to DAY,
    "week" to 7 * DAY, "month" to 30 * DAY, "year" to 365 * DAY,
    "секунд" to 1000L, "минут" to MINUTE, "час" to 60 * MINUTE, "день" to DAY, "дн" to DAY,
    "недел" to 7 * DAY, "месяц" to 30 * DAY, "год" to 365 * DAY, "лет" to 365 * DAY)

// Browse has rounded ages. Preserve order within ties and let Atom timestamps supersede estimates.
internal fun datedUploads(rows: List<SearchVideo>, now: Long) = rows.mapIndexedNotNull { index, video ->
    // Only the groups of the language that matched are filled.
    val age = relativeTime.find(video.detail.orEmpty())?.groupValues?.drop(1)?.filter { it.isNotEmpty() }
    val time = if (age == null) {
        if (!video.live) return@mapIndexedNotNull null
        now
    } else now - age[0].toLong().coerceAtMost(100_000) * units.getValue(age[1])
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
        Publication(video, atomTime(date) ?: return@mapNotNull null, fromTab = false)
    }
    return ChannelUpdate(author, items, false)
}
