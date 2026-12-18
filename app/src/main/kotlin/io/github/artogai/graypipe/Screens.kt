package io.github.artogai.graypipe

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.YouTubeLink

@Composable
internal fun LinkScreen(shared: String?, open: (VideoId) -> Unit) {
    var link by rememberSaveable { mutableStateOf(shared.orEmpty()) }
    var invalid by rememberSaveable { mutableStateOf(shared != null && YouTubeLink.parse(link) == null) }
    fun submit() {
        val id = YouTubeLink.parse(link)
        invalid = id == null
        if (id != null) open(id)
    }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it; invalid = false },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.video_link)) },
                    placeholder = { Text("https://youtu.be/…") },
                    singleLine = true,
                    isError = invalid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                )
                if (invalid) Text(stringResource(R.string.invalid_link), color = MaterialTheme.colorScheme.error)
                Button(onClick = ::submit, enabled = link.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.play_video))
                }
            }
        }
    }
}

@UnstableApi
@Composable
internal fun PlaybackScreen(player: Player?, failure: String?, retry: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        when {
            failure != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.playback_failed), color = Color.White)
                Text(failure, color = Color.LightGray, modifier = Modifier.padding(12.dp))
                Button(onClick = retry) { Text(stringResource(R.string.retry)) }
            }
            player == null -> CircularProgressIndicator()
            else -> AndroidView(
                factory = { PlayerView(it).apply {
                    keepScreenOn = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                } },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.player = null },
                update = { it.player = player },
            )
        }
    }
}
