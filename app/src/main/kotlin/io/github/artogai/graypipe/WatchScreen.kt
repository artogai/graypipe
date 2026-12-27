package io.github.artogai.graypipe

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalUriHandler
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.github.artogai.graypipe.core.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

@UnstableApi
@Composable
internal fun WatchScreen(
    playback: PlaybackController, comments: CommentProvider, mini: Boolean, tall: Boolean, browser: @Composable () -> Unit,
    play: (VideoId) -> Unit, visit: (Channel) -> Unit, openQueue: (PlayQueue) -> Unit,
    openLink: (LinkTarget) -> Unit, minimize: () -> Unit, expand: () -> Unit, close: () -> Unit,
    controls: (PlayerView, ExoPlayer) -> PlayerControls,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val state by playback.state.collectAsStateWithLifecycle()
    val id = state.video ?: return@BoxWithConstraints
    val player = state.player.exo
    val source = state.page
    // While no player exists, at the start or during recovery, show the row the video was opened from.
    val opened = remember(state.row) {
        state.row?.let { row -> OpenedRow.last?.takeIf { it.video == row } ?: OpenedRow(row, disk = false) }
    }
    val poster = opened?.takeIf { state.failure == null }
    val page = source != null || poster != null
    val title = source?.title ?: poster?.video?.title
    val author = source?.author ?: poster?.video?.let { it.author ?: it.channel?.title }
    // Configuration can lag a frame behind the window. Avoid resizing the paused video to stale insets.
    val landscape = maxWidth > maxHeight
    val full = !mini && (landscape || tall || !page)
    val motion = remember(id, landscape, page) { PlayerMotion(mini) }
    val moving by remember(motion, mini) {
        derivedStateOf { motion.dragging || motion.progress != (if (mini) 1f else 0f) }
    }
    LaunchedEffect(motion, mini, motion.dragging, motion.releaseCount) {
        if (!motion.dragging) motion.settle(mini)
    }
    var expanded by rememberSaveable(id.value) { mutableStateOf(false) }
    val first = state.watchInfo?.comments?.first
    val panel = remember(id, first) { first?.let(::CommentsPanel) }
    // A stream may have ended since the row was loaded, so the extraction decides once it is there.
    val live = if (source != null) (source as? Extraction.Hls)?.live == true else poster?.video?.live == true
    // Kept here, because the page leaves the composition while minimized.
    val scroll = key(id) {
        WatchScroll(rememberLazyListState(), rememberPagerState { if (live) 1 else 2 }, rememberLazyListState(), rememberLazyListState())
    }
    // Transient system bars must not resize the playback surface in fullscreen.
    val insets = if (full) WindowInsets.displayCutout else WindowInsets.safeDrawing
    // Only the drag reads it, so it needs no recomposition.
    val active = remember { arrayOfNulls<PlayerControls>(1) }
    val drag = with(motion) {
        Modifier.playerDrags(!landscape && !tall && page, { active[0]?.seeking == true }) { if (it) minimize() else expand() }
    }
    val viewport = with(motion) { Modifier.videoViewport(full) }
    val sheet = with(motion) { Modifier.slidingPage() }
    val bar = with(motion) { Modifier.slidingPage(bar = true) }
    // Match the letterbox around the camera cutout while keeping controls inside the safe area.
    Surface(Modifier.fillMaxSize(), color = if (full) Color.Black else MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(insets).clipToBounds().then(drag)) {
            if (mini || moving) {
                Box(Modifier.fillMaxSize().padding(bottom = miniHeight)) { browser() }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.progress) * .6f }.background(Color.Black))
            }
            if ((!mini || moving) && !full && page) {
                Box(Modifier.fillMaxSize().then(sheet).background(MaterialTheme.colorScheme.surface)) {
                    Column {
                        Spacer(Modifier.fillMaxWidth().aspectRatio(16f / 9))
                        WatchDetails(id, title, author, poster?.video?.channel, state.watchInfo, state.infoLoaded, scroll,
                            expanded, { expanded = !expanded }, play, visit,
                            WatchComments(!live, panel, comments) { player?.seekTo(it) }, state.place, openQueue, openLink)
                    }
                }
            }
            PlaybackScreen(id, player, state.failure, state.waitingForNetwork, state.chapters, state.height, state.hasNext,
                viewport, mini || moving, full, poster,
                { view, exo -> controls(view, exo).also { active[0] = it } }, close, playback::retry)
            // The opaque bar covers the video at the top of the lowered page instead of dimming it.
            if (mini || moving) Box(Modifier.fillMaxSize().then(bar)) {
                Box(Modifier.fillMaxSize()
                    .graphicsLayer { alpha = ((motion.progress - .6f) / .3f).coerceIn(0f, 1f) }
                    .background(Color(0xff242428)))
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = ((motion.progress - .8f) / .2f).coerceIn(0f, 1f) }) {
                    MiniBar(player, poster?.video?.image, poster?.disk == true, title, author,
                        loading = player == null && state.failure == null,
                        next = playback::next.takeIf { state.hasNext }, expand, close)
                }
            }
        }
    }
}

/** The page scrolls until the tabs reach the top. Below them, each tab has its own list. */
internal class WatchScroll(
    val page: LazyListState, val tabs: PagerState, val related: LazyListState, val comments: LazyListState,
) {
    // Scrolling up a list first moves the title away. Scrolling back reaches it after the list's own top.
    val titleFirst = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource) =
            if (available.y < 0) Offset(0f, -page.dispatchRawDelta(-available.y)) else Offset.Zero
    }
}

/**
 * A list at its end stays there when the page gets shorter. After fullscreen the system bars slide in: the page is
 * taller for a moment, the list fills it, and its last rows would then end up below the edge.
 */
@Composable
internal fun KeepEnd(list: LazyListState) = LaunchedEffect(list) {
    var height = list.layoutInfo.viewportSize.height
    // A list that fits is at its end as well, but the viewer sees its top.
    fun atEnd() = !list.canScrollForward && list.canScrollBackward
    var atEnd = atEnd()
    snapshotFlow { list.layoutInfo.viewportSize.height to list.canScrollForward }.collect { (now, more) ->
        if (atEnd && more && now < height) list.dispatchRawDelta((height - now).toFloat())
        height = now
        atEnd = atEnd()
    }
}

internal class WatchComments(
    /** False for live broadcasts, which have chat instead of comments. */
    val available: Boolean,
    val panel: CommentsPanel?, val api: CommentProvider,
    val seek: (Long) -> Unit,
)

@Composable
private fun WatchDetails(
    id: VideoId, title: String?, author: String?, channel: Channel?, info: WatchInfo?, loaded: Boolean, scroll: WatchScroll,
    expanded: Boolean, toggle: () -> Unit, play: (VideoId) -> Unit, visit: (Channel) -> Unit, talk: WatchComments,
    place: QueuePlace?, openQueue: (PlayQueue) -> Unit, openLink: (LinkTarget) -> Unit,
) {
    val entry = info?.comments
    val pager = scroll.tabs
    // Rotating or minimizing during a switch stops it halfway, and the pager keeps that place.
    LaunchedEffect(pager) { if (pager.currentPageOffsetFraction != 0f) pager.scrollToPage(pager.currentPage) }
    val showComments = talk.available && pager.currentPage == 1
    // The pager composes the next page during a drag. Only the page it settles on may send requests.
    val settled = talk.available && pager.settledPage == 1
    val panel = talk.panel
    val list = panel?.shown
    val scope = rememberCoroutineScope()
    val endVisible by remember(scroll.comments) {
        derivedStateOf { scroll.comments.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: -1) >= it.totalItemsCount - 4 } }
    }
    LaunchedEffect(settled, list, list?.comments, list?.problem, endVisible) {
        if (settled && list != null && list.more && endVisible && list.problem == null) list.request(talk.api)
    }
    fun closeThread() {
        val panel = panel ?: return
        panel.thread = null
        scope.launch { scroll.comments.scrollToItem(panel.returnTo.first, panel.returnTo.second) }
    }
    BackHandler(showComments && panel?.thread != null, ::closeThread)
    val uri = LocalUriHandler.current
    val follow: (TextTarget) -> Unit = { target ->
        when (target) {
            is TextTarget.Watch -> when {
                target.video == id && target.seconds != null -> talk.seek(checkNotNull(target.seconds) * 1000L)
                target.playlist != null -> openLink(LinkTarget(target.video, target.playlist))
                // A link to the video that already plays.
                target.video == id -> {}
                else -> play(target.video)
            }
            is TextTarget.Web -> YouTubeLink.parse(target.url)?.let(openLink) ?: runCatching { uri.openUri(target.url) }
            is TextTarget.Author -> visit(target.channel)
        }
    }
    val owner = info?.channel ?: channel
    val name = owner?.title ?: author
    val stats = if (expanded) listOf(info?.fullViews ?: info?.views, info?.fullDate ?: info?.date)
        else listOf(info?.views, info?.date)
    val detail = stats.filterNotNull().joinToString(" · ")
    val related = info?.related.orEmpty().filter(LocalSettings.current::shows)
    VideoListWidth(true) { width ->
        LazyColumn(Modifier.fillMaxSize(), state = scroll.page) {
            item {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).heightIn(min = 44.dp)
                        .padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title ?: stringResource(R.string.app_name), Modifier.weight(1f),
                            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Icon(painterResource(R.drawable.ic_down),
                            stringResource(R.string.description), Modifier.graphicsLayer { rotationZ = if (expanded) 180f else 0f })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (name != null) Row(Modifier.weight(1f, false).heightIn(min = 36.dp)
                            .clickable(enabled = owner != null) { owner?.let(visit) },
                            verticalAlignment = Alignment.CenterVertically) {
                            val avatar = Modifier.size(24.dp).clip(CircleShape)
                            if (owner?.image != null) Thumbnail(owner.image, avatar, false)
                            else Box(avatar.background(Color.DarkGray), contentAlignment = Alignment.Center) {
                                Text(name.take(1), style = MaterialTheme.typography.labelSmall)
                            }
                            Text(name, Modifier.padding(start = 7.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge)
                        }
                        if (!expanded && detail.isNotEmpty()) {
                            // Apart from the text, so its second line starts below the first.
                            if (name != null) Text("·", Modifier.padding(horizontal = 6.dp), color = Color.LightGray,
                                style = MaterialTheme.typography.bodySmall)
                            // Two lines fit the height of the row, so the page does not shift.
                            Text(detail, Modifier.widthIn(max = 196.dp), color = Color.LightGray, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (expanded) {
                        if (detail.isNotBlank()) Text(detail, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        info?.description?.let {
                            SelectionContainer { Text(linked(it, info.links, follow), Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                    // Known as soon as the video opens, so the page does not shift.
                    if (place != null) Row(Modifier.fillMaxWidth().clickable { openQueue(place.queue) }.heightIn(min = 32.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(place.queue.playlist.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge)
                        Text("${place.number} / ${place.size}${if (place.more) "+" else ""}", color = Color.LightGray,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider(Modifier.padding(top = 6.dp), color = Color.White.copy(alpha = .12f))
                }
            }
            item(key = "tabs") {
                Column(Modifier.fillParentMaxHeight()) {
                    WatchTabs(talk.available, showComments) { comments ->
                        scope.launch { pager.animateScrollToPage(if (comments) 1 else 0) }
                    }
                    HorizontalPager(pager, Modifier.weight(1f).nestedScroll(scroll.titleFirst),
                        verticalAlignment = Alignment.Top) { index ->
                        KeepEnd(if (index == 1) scroll.comments else scroll.related)
                        val end = PaddingValues(bottom = 12.dp)
                        if (index == 1) LazyColumn(Modifier.fillMaxSize(), scroll.comments, end) {
                            commentItems(entry, loaded, panel, follow, open = { comment ->
                                comment.repliesFrom?.let { cursor ->
                                    panel?.returnTo = scroll.comments.firstVisibleItemIndex to scroll.comments.firstVisibleItemScrollOffset
                                    panel?.let { it.thread = comment to it.replies(cursor) }
                                    scope.launch { scroll.comments.scrollToItem(0) }
                                }
                            }, close = ::closeThread)
                        } else LazyColumn(Modifier.fillMaxSize(), scroll.related, end) {
                            items(related, key = { it.key }) { video ->
                                VideoRow(video, width, { play(video.id) }, visit)
                            }
                            if (related.isEmpty()) item {
                                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                    if (!loaded) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                    else Text(stringResource(R.string.no_recommendations), color = Color.LightGray)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniBar(
    player: Player?, image: String?, disk: Boolean, title: String?, author: String?, loading: Boolean,
    next: (() -> Unit)?, expand: () -> Unit, close: () -> Unit,
) {
    var playing by remember(player) {
        mutableStateOf(player != null && player.playWhenReady && player.playbackState != Player.STATE_ENDED)
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            }
        }
        playing = player != null && player.playWhenReady && player.playbackState != Player.STATE_ENDED
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            // The row's thumbnail stands in for the video. Links and other pages may not have one.
            if (image != null || loading) Box(Modifier.fillMaxHeight().width(104.dp).clickable(onClick = expand),
                contentAlignment = Alignment.Center) {
                if (image != null) Thumbnail(image, Modifier.fillMaxSize(), disk)
                if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            Column(Modifier.weight(1f).fillMaxHeight().clickable(onClick = expand)
                .padding(start = if (image != null || loading) 10.dp else 14.dp, end = 4.dp),
                verticalArrangement = Arrangement.Center) {
                Text(title ?: stringResource(R.string.app_name), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                author?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = Color.LightGray) }
            }
            // Keep the button while the next video loads, or the title jumps.
            IconButton(enabled = player != null, onClick = {
                if (player == null) Unit else if (playing) player.pause() else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                    player.play()
                }
            }) {
                Icon(painterResource(if (playing || loading) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (playing || loading) R.string.pause else R.string.play_video), Modifier.size(26.dp))
            }
            IconButton(onClick = { next?.invoke() }, enabled = next != null) {
                Icon(painterResource(R.drawable.ic_next), stringResource(R.string.next_video), Modifier.size(26.dp))
            }
            Action(R.drawable.ic_clear, R.string.close_video, close)
        }
        if (player != null) MiniProgress(player, playing, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun MiniProgress(player: Player, playing: Boolean, modifier: Modifier) {
    // Reading the tick only while drawing invalidates the draw phase, not composition.
    var tick by remember(player) { mutableIntStateOf(0) }
    LaunchedEffect(player, playing) {
        tick++
        while (playing) {
            delay(500)
            tick++
        }
    }
    val color = MaterialTheme.colorScheme.primary
    Box(modifier.fillMaxWidth().height(2.dp).background(Color.DarkGray).drawBehind {
        tick
        val progress = if (player.duration > 0) (player.currentPosition.toFloat() / player.duration).coerceIn(0f, 1f) else 0f
        drawRect(color, size = size.copy(width = size.width * progress))
    })
}
