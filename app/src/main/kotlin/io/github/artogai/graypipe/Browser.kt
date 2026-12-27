package io.github.artogai.graypipe

import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.*
import androidx.compose.foundation.text.input.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.delay

// Retain only the current navigation stack while the activity hosts the player.
internal class BrowserState {
    val homeScroll = LazyListState()
    // A channel or a shared link opened from the player replaces Settings, which would otherwise cover it.
    fun visit(owner: Channel) {
        settings = false
        playlist?.let { covered += it to channel }
        playlist = null
        channel = ChannelState(owner)
    }

    fun visit(queue: PlaylistState) {
        settings = false
        if (playlist?.queue !== queue) playlist = PlaylistPage(queue)
    }

    var searching by mutableStateOf(false)
    var editing by mutableStateOf(false)
    val input = TextFieldState()
    val query get() = input.text.toString()
    var filter by mutableStateOf(SearchFilter.ALL)
    var results by mutableStateOf<ResultList?>(null)
    var channel by mutableStateOf<ChannelState?>(null)
    /** Covers the page it was opened from, which keeps its place. */
    var playlist by mutableStateOf<PlaylistPage?>(null)
    // A channel opened from a playlist covers it and the channel below. Back brings both back.
    private val covered = mutableListOf<Pair<PlaylistPage, ChannelState?>>()
    /** Changes with every page that opens or closes. */
    val place get() = listOf(channel, playlist, results, searching, editing, settings)
    val home get() = !searching && channel == null && playlist == null
    var rejected by mutableStateOf<String?>(null)
    var settings by mutableStateOf(false)

    fun start(filter: SearchFilter) {
        searching = true
        this.filter = filter
        edit("")
    }

    fun edit(text: String) {
        input.setTextAndPlaceCursorAtEnd(text)
        editing = true
        rejected = null
    }

    fun receive(link: String) {
        if (YouTubeLink.find(link) == null) {
            settings = false
            playlist = null
            channel = null
            covered.clear()
            results = null
            start(SearchFilter.ALL)
            edit(link)
            rejected = this.query
        }
    }

    fun submit(text: String, open: (LinkTarget) -> Unit) {
        val query = text.trim().ifEmpty { return }
        edit(query)
        val link = YouTubeLink.parse(query)
        if (link == null && looksLikeLink(query)) {
            rejected = this.query
            return
        }
        editing = false
        if (link != null) {
            if (results == null) {
                input.clearText()
                searching = false
            } else restoreQuery()
            open(link)
        } else results = ResultList(Feed.Query(query, filter))
    }

    private fun restoreQuery() {
        val query = results?.data?.feed as? Feed.Query ?: return
        input.setTextAndPlaceCursorAtEnd(query.text)
        filter = query.filter
    }

    fun back() {
        when {
            settings -> settings = false
            playlist != null -> playlist = null
            channel != null -> {
                val below = covered.removeLastOrNull()
                playlist = below?.first
                channel = below?.second
            }
            editing && results != null -> {
                restoreQuery()
                editing = false
                rejected = null
            }
            else -> {
                searching = false
                results = null
                editing = false
                input.clearText()
            }
        }
    }
}

@Composable
internal fun Browser(
    state: BrowserState, api: SearchProvider, subscriptions: SubscriptionModel, playback: PlaybackController, play: (VideoId) -> Unit,
    openLink: (LinkTarget) -> Unit,
) {
    BackHandler(!state.home || state.settings, state::back)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            val channel = state.channel
            val playlist = state.playlist
            when {
                state.settings -> SettingsScreen(LocalContext.current.graph.settings, subscriptions, state::back)
                playlist != null -> {
                    val about = playlist.queue.playlist
                    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Action(R.drawable.ic_back, R.string.back, state::back)
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(about.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val detail = listOfNotNull(about.channel?.title, about.detail).joinToString(" · ")
                            if (detail.isNotEmpty()) Text(detail, color = Color.LightGray,
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    key(playlist) {
                        Results(playlist.queue.list, api, play, state::visit, scroll = playlist.scroll, current = {
                            playback.state.value.run { video.takeIf { place?.queue === playlist.queue } }
                        })
                    }
                }
                channel != null -> {
                    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Action(R.drawable.ic_back, R.string.back, state::back)
                        ChannelHeader(channel.initial, subscriptions)
                    }
                    key(channel) {
                        ChannelPages(channel, api, play) { chosen ->
                            state.visit(playback.state.value.playlist(chosen, api))
                        }
                    }
                }
                state.searching -> {
                    SearchBar(state, openLink)
                    HorizontalDivider(color = Color.White.copy(alpha = .12f))
                    if (state.editing) Suggestions(state, api, openLink)
                    else state.results?.let { list ->
                        Results(list, api, play, state::visit)
                    }
                }
                else -> Home(state, subscriptions, play)
            }
        }
    }
}

@Composable
internal fun Action(icon: Int, label: Int, click: () -> Unit) {
    IconButton(onClick = click) { Icon(painterResource(icon), stringResource(label)) }
}

@Composable
private fun SearchBar(state: BrowserState, open: (LinkTarget) -> Unit) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(state.editing) {
        if (state.editing) focus.requestFocus() else manager.clearFocus()
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Action(R.drawable.ic_back, R.string.back, state::back)
        BasicTextField(
            state = state.input,
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.weight(1f).focusRequester(focus).onFocusChanged {
                if (it.isFocused) state.editing = true
            }.padding(vertical = 14.dp),
            textStyle = MaterialTheme.typography.titleMedium.copy(color = Color.White),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            onKeyboardAction = { state.submit(state.query, open) },
            decorator = { field ->
                Box {
                    if (state.query.isEmpty()) Text(stringResource(R.string.search_hint), color = Color.LightGray, maxLines = 1)
                    field()
                }
            },
        )
        if (state.query.isNotEmpty()) Action(R.drawable.ic_clear, R.string.clear_search) { state.edit("") }
        Box {
            CompositionLocalProvider(LocalContentColor provides
                if (state.filter == SearchFilter.ALL) Color.White else MaterialTheme.colorScheme.primary) {
                Action(R.drawable.ic_filter, R.string.filter_search) { menu = true }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for ((type, label) in listOf(SearchFilter.ALL to R.string.all_results,
                    SearchFilter.VIDEOS to R.string.videos, SearchFilter.CHANNELS to R.string.channels)) {
                    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                        menu = false
                        state.filter = type
                        if (state.query.isNotBlank() && !looksLikeLink(state.query)) state.submit(state.query, open)
                    }, trailingIcon = {
                        if (type == state.filter) Icon(painterResource(R.drawable.ic_check), null)
                    })
                }
            }
        }
    }
}

@Composable
private fun Suggestions(state: BrowserState, api: SearchProvider, open: (LinkTarget) -> Unit) {
    val query = state.query.trim()
    if (state.rejected == state.query) {
        Text(stringResource(R.string.invalid_link), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        return
    }
    if (query.isEmpty()) return
    if (looksLikeLink(query)) {
        val link = YouTubeLink.parse(query)
        TextButton(onClick = { state.submit(query, open) }) {
            Text(stringResource(when {
                link?.channel != null -> R.string.open_channel
                link != null && link.video == null -> R.string.open_playlist
                else -> R.string.play_video
            }))
        }
        return
    }
    var hints by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(query) {
        delay(120)
        hints = try { api.suggestions(query) } catch (_: SearchFailure) { emptyList() }
    }
    LazyColumn {
        items(hints, key = { it }) { hint ->
            Row(Modifier.fillMaxWidth().clickable { state.submit(hint, open) }.padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_search), null, Modifier.size(18.dp), tint = Color.Gray)
                Text(hint, Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp), maxLines = 2)
                Action(R.drawable.ic_insert, R.string.edit_suggestion) { state.edit(hint) }
            }
        }
    }
}
