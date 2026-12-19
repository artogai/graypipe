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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import io.github.artogai.graypipe.core.*

internal class ResultList(feed: Feed) {
    val data = SearchResults(feed)
    val scroll = LazyListState()
    var page by mutableStateOf<SearchPage?>(null)
    var problem by mutableStateOf<SearchProblem?>(null)
    var manual by mutableStateOf(false)

    suspend fun fetch(api: SearchProvider) {
        try {
            val previous = page?.items?.size ?: 0
            data.load(api)
            page = data.page
            manual = page?.items?.size == previous
        } catch (e: SearchFailure) {
            problem = e.problem
        }
    }
}

@Composable
internal fun Results(list: ResultList, api: SearchProvider, play: (VideoId) -> Unit, visit: ((Channel) -> Unit)?) {
    val page = list.page
    val problem = list.problem
    val more = page == null || page.next != null
    val endVisible by remember(list) {
        derivedStateOf { (list.scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= (list.page?.items?.size ?: 0) - 4 }
    }
    LaunchedEffect(list, page, problem, endVisible, list.manual) {
        if (more && endVisible && problem == null && !list.manual) list.fetch(api)
    }
    LazyColumn(modifier = Modifier.widthIn(max = 620.dp), state = list.scroll, contentPadding = PaddingValues(vertical = 8.dp)) {
        page?.correction?.let { item { Text(stringResource(R.string.corrected, it), Modifier.padding(16.dp)) } }
        items(page?.items.orEmpty(), key = { it.key }, contentType = { it is Channel }) { row ->
            when (row) {
                is Channel -> ChannelRow(row) { visit?.invoke(row) }
                is SearchVideo -> VideoRow(row, { play(row.id) }, visit)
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
                    more && list.manual -> TextButton(onClick = { list.manual = false }) { Text(stringResource(R.string.load_more)) }
                    more -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    page.items.isEmpty() -> Text(stringResource(R.string.no_results))
                }
            }
        }
    }
}

@Composable
private fun Thumbnail(url: String?, modifier: Modifier) {
    val context = LocalContext.current
    val request = remember(context, url) {
        ImageRequest.Builder(context).data(url).diskCachePolicy(CachePolicy.DISABLED).build()
    }
    AsyncImage(request, null, modifier.background(Color(0xFF27272A)), contentScale = ContentScale.Crop)
}

@Composable
private fun ChannelRow(channel: Channel, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Thumbnail(channel.image, Modifier.size(64.dp).clip(CircleShape))
        Column {
            Text(channel.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            channel.detail?.let { Detail(it) }
        }
    }
}

@Composable
private fun Detail(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = Color(0xFFB6B6BC), style = MaterialTheme.typography.bodySmall,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun VideoRow(video: SearchVideo, open: () -> Unit, visit: ((Channel) -> Unit)?) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth(.44f).aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp))) {
            Thumbnail(video.image, Modifier.matchParentSize())
            val label = if (video.live) stringResource(R.string.live) else video.duration
            if (label != null) {
                Text(label, Modifier.align(Alignment.BottomEnd).padding(4.dp)
                    .background(if (video.live) Color(0xFFBC142B) else Color.Black.copy(.84f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(video.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            val channel = video.channel
            if (channel != null && visit != null) {
                Detail(channel.title, Modifier.clickable { visit(channel) }.padding(vertical = 4.dp))
            } else if (visit != null) video.author?.let { Detail(it, Modifier.padding(vertical = 4.dp)) }
            video.detail?.let { Detail(it) }
        }
    }
}
