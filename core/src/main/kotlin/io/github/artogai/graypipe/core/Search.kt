package io.github.artogai.graypipe.core

import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface SearchProvider {
    suspend fun suggestions(query: String): List<String>
    suspend fun page(feed: Feed, continuation: String? = null): SearchPage
    /** The ID of the channel that [LinkTarget.channel] names. Null if there is none. */
    suspend fun channelId(name: String): String? = null
}

enum class SearchFilter { ALL, VIDEOS, CHANNELS }
enum class ChannelTab { VIDEOS, LIVE, SHORTS, PLAYLISTS }

sealed interface Feed {
    data class Query(val text: String, val filter: SearchFilter = SearchFilter.ALL) : Feed
    // A null tab opens the first available section in ChannelTab order.
    data class Uploads(val channel: Channel, val tab: ChannelTab? = null) : Feed
    /** The videos of a playlist in its own order. */
    data class Contents(val playlist: Playlist) : Feed
}

sealed interface SearchItem {
    val title: String
    val image: String?
    val key: String
}

data class Channel(
    val id: String, override val title: String, override val image: String? = null, val detail: String? = null,
) : SearchItem {
    override val key get() = "channel:$id"

    /** A link brings no name, and a mention only the `@name`. The page of the channel knows both. */
    fun named(page: Channel?) = if (page != null && (title.isEmpty() || title.startsWith("@")))
        copy(title = page.title, image = image ?: page.image) else this
}

data class SearchVideo(
    val id: VideoId, override val title: String, override val image: String?,
    val author: String?, val channel: Channel?, val duration: String?, val live: Boolean, val detail: String?,
    /** A scheduled stream or premiere. It cannot play until it starts. */
    val upcoming: Boolean = false,
    /** From YouTube's Shorts, so vertical or square. Known only from the lists that say so. */
    val short: Boolean = false,
    /** Only paying members of the channel can play it, at least for now. */
    val members: Boolean = false,
) : SearchItem {
    override val key get() = "video:${id.value}"
    /** Known not to play without waiting or paying. */
    val locked get() = upcoming || members
}

/** [detail] is YouTube's text for the number of videos. */
data class Playlist(
    val id: String, override val title: String, override val image: String?, val channel: Channel?, val detail: String?,
) : SearchItem {
    override val key get() = "playlist:$id"
}

/** Search language and country. Unset fields follow the device. */
data class SearchRegion(val language: String? = null, val country: String? = null) {
    /** The feed reads ages and writes views in Russian or English. Other languages get it in English. */
    val russian get() = (language ?: Locale.getDefault().language) == "ru"
}

data class SearchPage(
    val items: List<SearchItem>, val next: String?, val correction: String? = null,
    val channelTabs: List<ChannelTab>? = null,
    /** The name of the playlist these videos belong to. Only its first page has it. */
    val title: String? = null,
    /** The channel as its own page names it. Continuations lack it. */
    val owner: Channel? = null,
)

enum class SearchProblem { NETWORK, RATE_LIMIT, FORMAT }
class SearchFailure(val problem: SearchProblem) : Exception(problem.name)

fun looksLikeLink(text: String) = text.trimStart().let {
    it.startsWith("https:", true) || it.startsWith("http:", true) ||
        it.startsWith("www.", true) || it.startsWith("youtu.be/", true) ||
        it.startsWith("youtube.com/", true) || it.startsWith("m.youtube.com/", true) ||
        it.startsWith("music.youtube.com/", true)
}

// One instance per submitted query or channel. Call from a single UI thread.
class SearchResults(feed: Feed) {
    var feed = feed
        private set
    private val seen = mutableSetOf<String>()
    private val loaded = MutableStateFlow<SearchPage?>(null)
    val pages: StateFlow<SearchPage?> = loaded.asStateFlow()
    val page get() = loaded.value
    private var fetching = false

    suspend fun load(provider: SearchProvider) {
        if (fetching || page?.next == null && page != null) return
        fetching = true
        try {
            val next = page?.next
            val asked = feed
            val request = if (asked is Feed.Uploads && asked.tab == null && next != null) {
                asked.copy(tab = page?.channelTabs?.firstOrNull() ?: ChannelTab.VIDEOS)
            } else asked
            val response = provider.page(request, next)
            currentCoroutineContext().ensureActive()
            if (next != null) seen += next
            if (asked is Feed.Uploads) feed = asked.copy(channel = asked.channel.named(response.owner))
            loaded.value = SearchPage(
                (page?.items.orEmpty() + response.items).distinctBy { it.key },
                response.next?.takeUnless { it in seen },
                page?.correction ?: response.correction,
                page?.channelTabs ?: response.channelTabs,
                page?.title ?: response.title,
                page?.owner ?: response.owner,
            )
        } finally {
            fetching = false
        }
    }
}
