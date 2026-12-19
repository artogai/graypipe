package io.github.artogai.graypipe

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import io.github.artogai.graypipe.core.Chapter
import android.view.LayoutInflater
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

@UnstableApi
@Composable
internal fun PlaybackScreen(
    player: ExoPlayer?, failure: String?, waitingForNetwork: Boolean, chapters: List<Chapter>, height: Int?,
    controls: (PlayerView, ExoPlayer) -> PlayerControls,
    anotherLink: () -> Unit,
    retry: () -> Unit,
) {
    // Transient system bars overlay fullscreen playback. Resizing the surface during
    // their animation can leave a stale crop after rotating an AndroidView.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val insets = if (landscape) WindowInsets.displayCutout else WindowInsets.safeDrawing
    Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(insets), contentAlignment = Alignment.Center) {
        when {
            failure != null -> Column(
                Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.playback_failed), style = MaterialTheme.typography.titleLarge, color = Color.White)
                val reason = when (failure) {
                    "RATE_LIMITED", "HTTP 429" -> stringResource(R.string.rate_limit)
                    "ATTESTATION" -> stringResource(R.string.session_rejected)
                    "RESTRICTED" -> stringResource(R.string.restricted)
                    "DECODER" -> stringResource(R.string.decoder_failure)
                    "NETWORK" -> stringResource(R.string.network_failure)
                    else -> stringResource(R.string.unavailable, failure)
                }
                Text(reason, color = Color.LightGray)
                if (failure != "RATE_LIMITED" && failure != "HTTP 429") {
                    Button(onClick = retry) { Text(stringResource(R.string.retry)) }
                }
                TextButton(onClick = anotherLink) { Text(stringResource(R.string.back), color = Color.White) }
            }
            player == null -> {
                if (waitingForNetwork) Text(stringResource(R.string.waiting_network), color = Color.White)
                else CircularProgressIndicator()
                TextButton(onClick = anotherLink, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    Text(stringResource(R.string.back), color = Color.White)
                }
            }
            else -> key(player) {
                AndroidView(
                    factory = {
                        val view = LayoutInflater.from(it).inflate(R.layout.player, android.widget.FrameLayout(it), false) as PlayerView
                        view.tag = controls(view, player)
                        view
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { (it.tag as PlayerControls).release() },
                    update = { (it.tag as PlayerControls).update(chapters, height) },
                )
            }
        }
    }
}
