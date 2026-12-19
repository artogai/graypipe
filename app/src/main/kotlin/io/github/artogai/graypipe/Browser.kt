package io.github.artogai.graypipe

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.*
import androidx.compose.foundation.text.input.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.delay

// Retain only the current navigation stack while the activity hosts the player.
internal class BrowserState {
    var searching by mutableStateOf(false)
    var editing by mutableStateOf(false)
    val input = TextFieldState()
    val query get() = input.text.toString()
    var filter by mutableStateOf(SearchFilter.ALL)
    var results by mutableStateOf<ResultList?>(null)
    var channel by mutableStateOf<ResultList?>(null)
    var rejected by mutableStateOf<String?>(null)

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
        if (YouTubeLink.parse(link) == null) {
            channel = null
            results = null
            start(SearchFilter.ALL)
            edit(link)
            rejected = this.query
        }
    }

    fun submit(text: String, play: (VideoId) -> Unit) {
        val query = text.trim().ifEmpty { return }
        edit(query)
        val id = YouTubeLink.parse(query)
        if (id == null && looksLikeLink(query)) {
            rejected = this.query
            return
        }
        editing = false
        if (id != null) {
            if (results == null) {
                input.clearText()
                searching = false
            } else restoreQuery()
            play(id)
        } else results = ResultList(Feed.Query(query, filter))
    }

    private fun restoreQuery() {
        val query = results?.data?.feed as? Feed.Query ?: return
        input.setTextAndPlaceCursorAtEnd(query.text)
        filter = query.filter
    }

    fun back() {
        when {
            channel != null -> channel = null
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
internal fun Browser(state: BrowserState, api: SearchProvider, play: (VideoId) -> Unit) {
    BackHandler(state.searching, state::back)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            val channel = state.channel
            when {
                channel != null -> {
                    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Action(R.drawable.ic_back, R.string.back, state::back)
                        Text((channel.data.feed as Feed.Uploads).channel.title, style = MaterialTheme.typography.titleLarge)
                    }
                    Results(channel, api, play, null)
                }
                state.searching -> {
                    SearchBar(state, play)
                    HorizontalDivider(color = Color.White.copy(alpha = .12f))
                    if (state.editing) Suggestions(state, api, play)
                    else state.results?.let { list ->
                        Results(list, api, play) { state.channel = ResultList(Feed.Uploads(it)) }
                    }
                }
                else -> Home(state::start)
            }
        }
    }
}

@Composable
private fun Action(icon: Int, label: Int, click: () -> Unit) {
    IconButton(onClick = click) { Icon(painterResource(icon), stringResource(label)) }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun Home(search: (SearchFilter) -> Unit) {
    var channels by remember { mutableStateOf(false) }
    val find = { search(SearchFilter.ALL) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(60.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clickable { channels = true }.height(48.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.subscriptions), style = MaterialTheme.typography.titleLarge)
            Icon(painterResource(R.drawable.ic_down), null, Modifier.padding(start = 4.dp))
        }
        Spacer(Modifier.weight(1f))
        Action(R.drawable.ic_search, R.string.search_youtube, find)
    }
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
    if (channels) ModalBottomSheet(onDismissRequest = { channels = false }) {
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.your_channels), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.no_channels))
            TextButton(onClick = { channels = false; search(SearchFilter.CHANNELS) }) {
                Text(stringResource(R.string.find_channels))
            }
        }
    }
}

@Composable
private fun SearchBar(state: BrowserState, play: (VideoId) -> Unit) {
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
            onKeyboardAction = { state.submit(state.query, play) },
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
                        if (state.query.isNotBlank() && !looksLikeLink(state.query)) state.submit(state.query, play)
                    }, trailingIcon = {
                        if (type == state.filter) Icon(painterResource(R.drawable.ic_check), null)
                    })
                }
            }
        }
    }
}

@Composable
private fun Suggestions(state: BrowserState, api: SearchProvider, play: (VideoId) -> Unit) {
    val query = state.query.trim()
    if (state.rejected == state.query) {
        Text(stringResource(R.string.invalid_link), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        return
    }
    if (query.isEmpty()) return
    if (looksLikeLink(query)) {
        TextButton(onClick = { state.submit(query, play) }) { Text(stringResource(R.string.play_video)) }
        return
    }
    var hints by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(query) {
        delay(120)
        hints = try { api.suggestions(query) } catch (_: SearchFailure) { emptyList() }
    }
    LazyColumn {
        items(hints, key = { it }) { hint ->
            Row(Modifier.fillMaxWidth().clickable { state.submit(hint, play) }.padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_search), null, Modifier.size(18.dp), tint = Color.Gray)
                Text(hint, Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp), maxLines = 2)
                Action(R.drawable.ic_insert, R.string.edit_suggestion) { state.edit(hint) }
            }
        }
    }
}
