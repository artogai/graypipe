package io.github.artogai.graypipe

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.launch

/** [job] labels the log lines of one opened screen. The tabs of a channel share it. */
internal class ResultList(feed: Feed, private val job: String = LogLabel.job('p')) {
    val data = SearchResults(feed)
    // Created only for a page that does not bring its own.
    val scroll by lazy { LazyListState() }
    var page by mutableStateOf<SearchPage?>(null)
    var problem by mutableStateOf<SearchProblem?>(null)
    var manual by mutableStateOf(false)
    private var barren = 0
    // A page request outlives scrolling away, tab changes and leaving composition, so a response
    // that is already on its way is never thrown away and requested again. It ends with the list.
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() +
        kotlinx.coroutines.Dispatchers.Main.immediate)
    private var loading: kotlinx.coroutines.Job? = null

    fun request(api: SearchProvider): kotlinx.coroutines.Job {
        loading?.takeIf { it.isActive }?.let { return it }
        if (page == null && problem == null) Diagnostics.info("page", "$job open " + when (val feed = data.feed) {
            is Feed.Query -> "search filter=${feed.filter.name.lowercase()}"
            is Feed.Uploads -> "channel tab=${feed.tab?.name?.lowercase() ?: "first"}"
            is Feed.Contents -> "playlist"
        })
        return scope.launch(LogLabel(job)) { fetch(api) }.also { loading = it }
    }

    fun more() {
        barren = 0
        manual = false
    }

    private suspend fun fetch(api: SearchProvider) {
        try {
            val previous = page?.items.orEmpty()
            data.load(api)
            page = data.page
            val items = page?.items.orEmpty()
            // Hidden videos leave the end of the list in view, which would load a long playlist to its end.
            barren = if (items.drop(previous.size).any { (it as? SearchVideo)?.locked != true }) 0 else barren + 1
            manual = items.size == previous.size || barren >= 5
        } catch (e: SearchFailure) {
            Diagnostics.error("page", "$job shown=error problem=${e.problem}")
            problem = e.problem
        }
    }
}

/**
 * A playlist and its loaded videos. The player in the service keeps it, also after the activity is gone, so it holds
 * nothing of the screen. A scroll state would keep the whole activity in memory.
 */
internal class PlaylistState(private val opened: Playlist, private val api: SearchProvider) : PlayQueue {
    val list = ResultList(Feed.Contents(opened))
    // A link brings only the ID. The first page has the title.
    override val playlist get() = if (opened.title.isEmpty()) opened.copy(title = list.page?.title.orEmpty()) else opened
    override val pages get() = list.data.pages
    override fun request(): kotlinx.coroutines.Job {
        list.problem = null
        return list.request(api)
    }
}

/** The playlist that plays is loaded already. */
internal fun PlaybackState?.playlist(chosen: Playlist, api: SearchProvider) =
    (this?.place?.queue as? PlaylistState)?.takeIf { it.playlist.id == chosen.id } ?: PlaylistState(chosen, api)

/** The open page of a playlist. */
internal class PlaylistPage(val queue: PlaylistState) {
    val scroll = LazyListState()
}

@Composable
internal fun Results(
    list: ResultList, api: SearchProvider, play: (VideoId) -> Unit, visit: ((Channel) -> Unit)?, active: Boolean = true,
    scroll: LazyListState = list.scroll, current: () -> VideoId? = { null }, open: (Playlist) -> Unit = {},
) {
    val page = list.page
    val problem = list.problem
    val rows = page?.items.orEmpty().filter(LocalSettings.current::shows)
    val more = page == null || page.next != null
    // YouTube counts these videos in the number it shows for a playlist, so tell where they went.
    val hidden = if (list.data.feed !is Feed.Contents || LocalSettings.current.members) 0
        else page?.items.orEmpty().count { (it as? SearchVideo)?.members == true }
    val endVisible by remember(list) {
        // Count shown rows: hidden videos would otherwise keep the end out of reach.
        derivedStateOf { scroll.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: -1) >= it.totalItemsCount - 4 } }
    }
    LaunchedEffect(list, page, problem, endVisible, list.manual, active) {
        if (active && more && endVisible && problem == null && !list.manual) list.request(api)
    }
    // The player may have moved on while it covered the list. Bring its video to the top unless the row is in view.
    LaunchedEffect(list) {
        val index = current()?.let { id -> rows.indexOfFirst { (it as? SearchVideo)?.id == id } } ?: -1
        if (index < 0) return@LaunchedEffect
        // Until the first frame the layout is the one from before the player, without the mini-player.
        withFrameNanos {}
        val inView = scroll.layoutInfo.run {
            // Half a row is enough. The mini-player often cuts the lowest one, and a jump would only confuse.
            visibleItemsInfo.any { it.index == index && it.offset + it.size / 2 in viewportStartOffset..viewportEndOffset }
        }
        if (!inView) scroll.scrollToItem(index)
    }
    VideoListWidth(visit != null) { previewWidth ->
        LazyColumn(state = scroll, contentPadding = PaddingValues(vertical = 8.dp)) {
            page?.correction?.let { item { Text(stringResource(R.string.corrected, it), Modifier.padding(16.dp)) } }
            items(rows, key = { it.key }, contentType = { it::class }) { row ->
                when (row) {
                    is Channel -> ChannelRow(row) { visit?.invoke(row) }
                    is SearchVideo -> VideoRow(row, previewWidth, { play(row.id) }, visit)
                    is Playlist -> PlaylistRow(row, previewWidth) { open(row) }
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    when {
                        problem != null -> {
                            Text(stringResource(when (problem) {
                                SearchProblem.RATE_LIMIT -> R.string.rate_limit
                                SearchProblem.NETWORK -> R.string.network_failure
                                SearchProblem.FORMAT -> R.string.search_failed
                            }))
                            TextButton(onClick = { list.problem = null; list.manual = false }) { Text(stringResource(R.string.retry)) }
                        }
                        more && list.manual -> TextButton(onClick = list::more) { Text(stringResource(R.string.load_more)) }
                        more -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        hidden > 0 -> Text(pluralStringResource(R.plurals.members_hidden, hidden, hidden), color = Color.LightGray)
                        rows.isEmpty() -> Text(stringResource(R.string.no_results))
                    }
                }
            }
        }
    }
}

@Composable
internal fun Thumbnail(url: String?, modifier: Modifier, disk: Boolean) {
    val context = LocalContext.current
    val request = remember(context, url, disk) {
        ImageRequest.Builder(context).data(url).apply {
            if (disk) memoryCacheKey("feed:$url") else diskCachePolicy(CachePolicy.DISABLED)
        }.build()
    }
    AsyncImage(request, null, modifier.background(Color(0xFF27272A)), contentScale = ContentScale.Crop)
}

@Composable
internal fun ChannelRow(channel: Channel, disk: Boolean = false, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val avatar = Modifier.size(64.dp).clip(CircleShape)
        if (disk) ChannelAvatar(channel, avatar) else Thumbnail(channel.image, avatar, false)
        Column {
            Text(channel.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            channel.detail?.let { Detail(it) }
        }
    }
}

@Composable
private fun Detail(text: String, modifier: Modifier = Modifier, lines: Int = 1) {
    Text(text, modifier, color = Color(0xFFB6B6BC), style = MaterialTheme.typography.bodySmall,
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

/** The row a video was opened from. The watch page shows it until extraction finishes. */
internal class OpenedRow(val video: SearchVideo, val disk: Boolean) {
    companion object {
        // Set on the main thread just before the row's open callback selects the video.
        var last: OpenedRow? = null
    }
}

@Composable
internal fun VideoRow(video: SearchVideo, width: Dp?, open: () -> Unit, visit: ((Channel) -> Unit)?, disk: Boolean = false) {
    val modifier = Modifier.fillMaxWidth().clickable {
        OpenedRow.last = OpenedRow(video, disk)
        open()
    }.padding(horizontal = 12.dp, vertical = 7.dp)
    if (width == null) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VideoPreview(video, Modifier.fillMaxWidth(), disk)
            VideoInfo(video, visit, Modifier.fillMaxWidth(), stacked = true)
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            VideoPreview(video, Modifier.width(width), disk)
            VideoInfo(video, visit, Modifier.weight(1f).height(width * (9f / 16)))
        }
    }
}

@Composable
private fun VideoPreview(video: SearchVideo, modifier: Modifier, disk: Boolean) {
    val time = when {
        video.live -> stringResource(R.string.live)
        video.upcoming -> stringResource(R.string.upcoming)
        else -> video.duration
    }
    Preview(video.image, if (video.members) listOfNotNull(stringResource(R.string.members_only), time).joinToString(" · ") else time,
        modifier, disk, video.live)
}

@Composable
private fun PlaylistRow(playlist: Playlist, width: Dp?, open: () -> Unit) {
    val modifier = Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 12.dp, vertical = 7.dp)
    val title = @Composable { place: Modifier ->
        Text(playlist.title, place, style = MaterialTheme.typography.bodyMedium, lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    if (width == null) Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Preview(playlist.image, playlist.detail, Modifier.fillMaxWidth())
        title(Modifier)
    } else Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Preview(playlist.image, playlist.detail, Modifier.width(width))
        title(Modifier.weight(1f))
    }
}

@Composable
private fun Preview(image: String?, label: String?, modifier: Modifier, disk: Boolean = false, live: Boolean = false) {
    Box(modifier.aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp))) {
        Thumbnail(image, Modifier.matchParentSize(), disk)
        if (label != null) {
            Text(label, Modifier.align(Alignment.BottomEnd).padding(4.dp)
                .background(if (live) Color(0xFFBC142B) else Color.Black.copy(.84f), RoundedCornerShape(4.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun VideoInfo(video: SearchVideo, visit: ((Channel) -> Unit)?, modifier: Modifier, stacked: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        // Measure the channel and date first. Ellipsize the title within the remaining space.
        val title = if (stacked) Modifier else Modifier.weight(1f, fill = false)
        Text(video.title, title, style = MaterialTheme.typography.bodyMedium,
            lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
        val channel = video.channel
        if (channel != null && visit != null) {
            Detail(channel.title, Modifier.clickable { visit(channel) }.padding(top = 3.dp))
        } else if (visit != null) video.author?.let { Detail(it, Modifier.padding(top = 3.dp)) }
        // Views and age take a second line in languages with longer words.
        video.detail?.let { Detail(it, lines = 2) }
    }
}

@Composable
internal fun VideoListWidth(showChannel: Boolean, content: @Composable (Dp?) -> Unit) {
    BoxWithConstraints(Modifier.widthIn(max = 620.dp)) {
        // Keep two title lines and the metadata readable as system text grows.
        val available = maxWidth - 24.dp
        val minHeight = (if (!showChannel) 56.dp else 74.dp) * LocalDensity.current.fontScale
        val previewWidth = maxOf(available * .44f, minHeight * (16f / 9))
            .takeIf { it <= available * .50f }
        content(previewWidth)
    }
}
