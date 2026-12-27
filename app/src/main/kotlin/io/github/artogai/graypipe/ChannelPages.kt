package io.github.artogai.graypipe

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.launch

internal class ChannelState(owner: Channel) {
    private val job = LogLabel.job('p')
    val initial = ResultList(Feed.Uploads(owner), job)
    /** Named once the first page is there, if a link opened the channel. */
    val channel get() = (initial.data.feed as Feed.Uploads).channel
    // Opened after the first page.
    val lists by lazy { ChannelTab.entries.drop(1).associateWith { ResultList(Feed.Uploads(channel, it), job) } }
    // The first browse response contains the tab menu, even on channels without Videos.
    val tabs get() = initial.page?.channelTabs ?: listOf(ChannelTab.VIDEOS)
    val pager = PagerState { tabs.size.coerceAtLeast(1) }
}

@Composable
internal fun ChannelPages(state: ChannelState, api: SearchProvider, play: (VideoId) -> Unit, open: (Playlist) -> Unit) {
    val tabs = state.tabs
    val pager = state.pager
    val scope = rememberCoroutineScope()
    if (tabs.isEmpty()) {
        Text(stringResource(R.string.no_results))
        return
    }
    if (state.initial.page != null) {
        PrimaryTabRow(
            selectedTabIndex = pager.currentPage,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
        ) {
            tabs.forEachIndexed { index, tab ->
                val label = when (tab) {
                    ChannelTab.VIDEOS -> R.string.videos
                    ChannelTab.LIVE -> R.string.channel_live
                    ChannelTab.SHORTS -> R.string.shorts
                    ChannelTab.PLAYLISTS -> R.string.playlists
                }
                Tab(
                    selected = index == pager.currentPage,
                    onClick = { scope.launch { pager.animateScrollToPage(index) } },
                    modifier = Modifier.height(48.dp),
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(stringResource(label)) },
                )
            }
        }
    }
    // Pager may compose adjacent pages during a drag. Only the settled page can issue requests.
    HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) { index ->
        // Read the tabs here, as the page count does. They can arrive during a swipe, and the pager then
        // scrolls before this function recomposes with the new list. A channel can also turn out to have none.
        val tab = state.tabs.getOrNull(index) ?: return@HorizontalPager
        key(tab) {
            val list = if (index == 0) state.initial else state.lists.getValue(tab)
            Results(list, api, play, null, active = index == pager.settledPage, open = open)
        }
    }
}
