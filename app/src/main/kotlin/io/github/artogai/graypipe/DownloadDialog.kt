package io.github.artogai.graypipe

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.artogai.graypipe.core.*
import java.util.Locale
import kotlinx.coroutines.launch

private sealed interface Offer {
    object Loading : Offer
    class Ready(val options: DownloadOptions?) : Offer
}

/** Asks what to save: the video in one of its qualities, or only the sound. */
@Composable
internal fun DownloadDialog(video: VideoId, source: DownloadProvider, start: (String, DownloadOption) -> Unit, close: () -> Unit) {
    val offer by produceState<Offer>(Offer.Loading, video) { value = Offer.Ready(source.downloads(video)) }
    val options = (offer as? Offer.Ready)?.options
    val limit = LocalSettings.current.autoHeight
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    val lists = listOf(options?.videos.orEmpty(), options?.sounds.orEmpty())
    // Each tab keeps its own choice.
    val picked = rememberSaveable { mutableStateListOf(-1, -1) }
    // The quality that the player would choose, else the lowest. For sound the first one, which is the best M4A.
    fun selected(tab: Int) = picked[tab].takeIf { it >= 0 } ?: if (tab == 1) 0
        else lists[0].indexOfFirst { it.quality!! <= limit }.takeIf { it >= 0 } ?: lists[0].lastIndex
    val choice = lists[pager.currentPage].getOrNull(selected(pager.currentPage))
    // The download starts whatever the answer is. Without the permission only its progress stays hidden.
    val permission = rememberLauncherForActivityResult(RequestPermission()) { close() }
    val context = LocalContext.current
    // The popup stays on the screen for a moment and would take a second tap.
    var started by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.download)) },
        text = {
            Column {
                SecondaryTabRow(pager.currentPage, containerColor = Color.Transparent) {
                    listOf(R.string.download_video, R.string.download_audio).forEachIndexed { tab, label ->
                        Tab(tab == pager.currentPage, { scope.launch { pager.animateScrollToPage(tab) } },
                            text = { Text(stringResource(label)) })
                    }
                }
                // One height for both tabs, so the buttons stay in place.
                HorizontalPager(pager, Modifier.fillMaxWidth().height(264.dp), pageSpacing = 16.dp) { tab ->
                    val list = lists[tab]
                    Box(Modifier.fillMaxSize(), Alignment.Center) {
                        when {
                            offer is Offer.Loading -> CircularProgressIndicator()
                            list.isEmpty() -> Text(stringResource(R.string.download_unavailable))
                            else -> LazyColumn(Modifier.fillMaxSize()) {
                                itemsIndexed(list) { index, option -> OptionRow(option, index == selected(tab)) { picked[tab] = index } }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = choice != null, onClick = {
                if (started || options == null || choice == null) return@TextButton
                started = true
                start(options.title, choice)
                if (Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else close()
            }) { Text(stringResource(R.string.download)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun OptionRow(option: DownloadOption, selected: Boolean, pick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = pick).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, null)
        Text(option.name(), Modifier.padding(start = 12.dp).weight(1f))
        Text(size(option.bytes), color = Color.LightGray, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun DownloadOption.name() = when (type) {
    FileType.MP4, FileType.WEBM -> "${quality}p"
    FileType.M4A -> "M4A $kbps kbps"
    FileType.OGG -> "Opus $kbps kbps"
}

internal fun size(bytes: Long): String {
    val mega = bytes / 1e6
    return if (mega >= 1000) "%.1f GB".format(Locale.ROOT, mega / 1000)
        else if (mega >= 10) "%.0f MB".format(Locale.ROOT, mega) else "%.1f MB".format(Locale.ROOT, mega)
}
