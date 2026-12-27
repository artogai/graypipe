package io.github.artogai.graypipe

import android.icu.text.DateFormat
import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.dp
import io.github.artogai.graypipe.core.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
internal fun RowScope.ChannelHeader(list: ResultList, model: SubscriptionModel) {
    // The page can name a channel that a link opened.
    val page = list.page
    val owner = remember(list, page) { (list.data.feed as Feed.Uploads).channel }
    val subscriptions by model.channels.collectAsStateWithLifecycle()
    val following = subscriptions?.any { it.id == owner.id } == true
    var confirm by remember { mutableStateOf(false) }
    Text(owner.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.titleLarge)
    TextButton(enabled = subscriptions != null && owner.title.isNotEmpty(), onClick = {
        if (following) confirm = true
        else {
            val uploads = page?.takeIf { it.channelTabs?.firstOrNull() == ChannelTab.VIDEOS }
            model.follow(listOf(owner), uploads?.items.orEmpty().filterIsInstance<SearchVideo>())
        }
    }) {
        Text(stringResource(if (following) R.string.following else R.string.follow),
            color = if (following) Color.LightGray else MaterialTheme.colorScheme.primary)
    }
    if (confirm) UnsubscribeDialog(owner, model) { confirm = false }
}

@Composable
private fun UnsubscribeDialog(owner: Channel, model: SubscriptionModel, close: () -> Unit) {
    AlertDialog(onDismissRequest = close,
        text = { Text(stringResource(R.string.remove_subscription, owner.title)) },
        confirmButton = {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val button = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                val padding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                TextButton(onClick = close, modifier = button, contentPadding = padding) {
                    Text(stringResource(android.R.string.cancel), color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center)
                }
                FilledTonalButton(onClick = { close(); model.unfollow(owner.id) }, modifier = button,
                    contentPadding = padding, colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                    Text(stringResource(R.string.unfollow), textAlign = TextAlign.Center)
                }
            }
        })
}

@Composable
private fun SubscriptionRow(channel: Channel, model: SubscriptionModel, visit: () -> Unit) {
    val swipe = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(state = swipe, enableDismissFromStartToEnd = false, backgroundContent = {
        if (swipe.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(end = 16.dp),
                contentAlignment = Alignment.CenterEnd) {
                Text(stringResource(R.string.unfollow), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            ChannelRow(channel, disk = true) { visit() }
        }
    }
    if (swipe.settledValue == SwipeToDismissBoxValue.EndToStart) {
        UnsubscribeDialog(channel, model) {
            scope.launch { swipe.reset() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Home(state: BrowserState, model: SubscriptionModel, play: (VideoId) -> Unit) {
    var sheet by remember { mutableStateOf(false) }
    // Stop collecting while hidden. The feed flows then stop re-reading the database on every save.
    val channels by model.channels.collectAsStateWithLifecycle()
    val publications by model.videos.collectAsStateWithLifecycle()
    val progress by model.progress.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val search = { state.start(SearchFilter.ALL) }
    LaunchedEffect(message) {
        message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); model.message.value = null }
    }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable { sheet = true }.height(48.dp).padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.subscriptions), Modifier.weight(1f, false), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            Icon(painterResource(R.drawable.ic_down), null, Modifier.padding(start = 4.dp))
        }
        Action(R.drawable.ic_search, R.string.search_youtube, search)
        Action(R.drawable.ic_settings, R.string.settings) { state.settings = true }
    }
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        progress?.let { p ->
            if (p.done == 0) LinearProgressIndicator(Modifier.fillMaxSize(), trackColor = Color.DarkGray)
            else Box(Modifier.fillMaxSize().background(Color.DarkGray)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p.done.toFloat() / p.total)
                    .background(MaterialTheme.colorScheme.primary))
            }
        }
    }
    if (channels == null || publications == null) return
    if (channels.isNullOrEmpty()) EmptyHome(search)
    else {
        val pull = rememberPullToRefreshState()
        var feedback by remember { mutableStateOf(false) }
        LaunchedEffect(feedback) {
            if (feedback) {
                kotlinx.coroutines.delay(650)
                feedback = false
            }
        }
        PullToRefreshBox(state = pull, isRefreshing = feedback, onRefresh = {
            feedback = true
            model.refresh(true)
        }, modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter,
            indicator = {
                PullToRefreshDefaults.Indicator(state = pull, isRefreshing = feedback,
                    modifier = Modifier.align(Alignment.TopCenter))
            }) {
            FeedRows(publications.orEmpty(), state, progress, play)
        }
    }
    // A half-open sheet stays put when the keyboard appears and the filter ends up under it.
    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val filter = remember { TextFieldState() }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.your_channels), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { sheet = false; state.start(SearchFilter.CHANNELS) }) {
                Text(stringResource(R.string.find_channels))
            }
        }
        if (channels.isNullOrEmpty()) Text(stringResource(R.string.no_channels), Modifier.padding(24.dp))
        else {
            TextField(state = filter, modifier = Modifier.fillMaxWidth().padding(12.dp),
                placeholder = { Text(stringResource(R.string.find_in_channels)) },
                lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine)
            val selected = channels.orEmpty().filter { it.title.contains(filter.text, ignoreCase = true) }
            LazyColumn(Modifier.imePadding()) {
                if (selected.isEmpty()) item { Text(stringResource(R.string.no_results), Modifier.padding(16.dp)) }
                items(selected, key = { it.id }) { channel ->
                    SubscriptionRow(channel, model) { sheet = false; state.visit(channel) }
                }
            }
        }
    }
}

@Composable
private fun FeedRows(rows: List<SearchVideo>, state: BrowserState, progress: RefreshState?, play: (VideoId) -> Unit) {
    val scroll = state.homeScroll
    val scope = rememberCoroutineScope()
    val atTop by remember { derivedStateOf { !scroll.canScrollBackward } }
    var head by remember { mutableStateOf(rows.firstOrNull()?.id) }
    val newest = rows.firstOrNull()?.id
    if (atTop && !scroll.isScrollInProgress && newest != head) {
        // Keep the top pinned on insert. Away from the top, LazyColumn preserves the visible key.
        SideEffect { scroll.requestScrollToItem(0) }
    }
    LaunchedEffect(atTop, newest) {
        if (atTop || head == null) head = rows.firstOrNull()?.id
    }
    val count = remember(rows, head) { rows.indexOfFirst { it.id == head } }
    VideoListWidth(true) { width ->
        LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(vertical = 8.dp)) {
            if (rows.isEmpty()) item {
                Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (progress == null) stringResource(R.string.empty_feed)
                        else stringResource(R.string.loading_feed, progress.done, progress.total), color = Color.LightGray)
                }
            }
            items(rows, key = { it.key }) { video ->
                VideoRow(video, width, { play(video.id) }, state::visit, disk = true)
            }
        }
    }
    if (!atTop && count > 0) FilledTonalButton(
        onClick = { scope.launch { scroll.scrollToItem(0) } }, modifier = Modifier.padding(top = 8.dp)
    ) { Text(stringResource(R.string.new_uploads, count)) }
}

/**
 * Writes an age as DateUtils does, which knows only the language of the phone. The feed follows the language
 * chosen for YouTube, like its titles.
 */
internal class AgeText(private val now: Long, locale: Locale) {
    private val language = ULocale.forLocale(locale)
    private val relative = RelativeDateTimeFormatter.getInstance(language, null, RelativeDateTimeFormatter.Style.LONG,
        DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE)
    private val zone = ZoneId.systemDefault()
    private val today = date(now)
    private fun date(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

    fun of(time: Long): String {
        val minutes = ((now - time) / MINUTE).coerceAtLeast(0)
        fun ago(count: Long, unit: RelativeDateTimeFormatter.RelativeUnit) =
            relative.format(count.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
        if (minutes < 60) return ago(minutes, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
        if (minutes < 24 * 60) return ago(minutes / 60, RelativeDateTimeFormatter.RelativeUnit.HOURS)
        val day = date(time)
        val days = ChronoUnit.DAYS.between(day, today)
        if (minutes < 7 * 24 * 60) return if (days == 1L)
            relative.format(RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
            else ago(days, RelativeDateTimeFormatter.RelativeUnit.DAYS)
        return DateFormat.getInstanceForSkeleton("yMMMd", language).format(java.util.Date(time))
    }
}

/** Feed rows with their age, formatted when the feed changes rather than during composition. */
internal fun feedRows(rows: List<Publication>, now: Long, russian: Boolean): List<SearchVideo> {
    val device = Locale.getDefault()
    val ages = AgeText(now, if (russian) Locale.forLanguageTag("ru") else device.takeIf { it.language == "en" } ?: Locale.ENGLISH)
    return rows.map { feedRow(it, ages, russian) }
}

private fun feedRow(item: Publication, ages: AgeText, russian: Boolean): SearchVideo {
    val video = item.video
    val age = ages.of(item.published)
    // The names of several authors can come before the views.
    val views = video.detail?.split(" · ")?.lastOrNull { "views" in it || "просмотр" in it }
    return video.copy(detail = listOfNotNull(views?.let { shortViews(it, russian) }, age).joinToString(" · "))
}

@Composable
private fun EmptyHome(find: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Image(painterResource(R.drawable.ic_graypipe), null, Modifier.size(68.dp).clip(RoundedCornerShape(20.dp)))
            Text(stringResource(R.string.no_channels), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.home_hint), color = Color.LightGray, textAlign = TextAlign.Center)
            Button(onClick = find, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                Icon(painterResource(R.drawable.ic_search), null, Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.search_youtube))
            }
        }
    }
}
