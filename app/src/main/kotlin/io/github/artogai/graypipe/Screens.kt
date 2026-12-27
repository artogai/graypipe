package io.github.artogai.graypipe

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import io.github.artogai.graypipe.core.Chapter
import io.github.artogai.graypipe.core.PlaybackFailure
import io.github.artogai.graypipe.core.VideoId
import android.view.LayoutInflater
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

@UnstableApi
@Composable
internal fun PlaybackScreen(
    video: VideoId, player: ExoPlayer?, failure: PlaybackFailure?, waitingForNetwork: Boolean, chapters: List<Chapter>, height: Int?, hasNext: Boolean,
    modifier: Modifier, mini: Boolean, full: Boolean, poster: OpenedRow?,
    controls: (PlayerView, ExoPlayer) -> PlayerControls,
    anotherLink: () -> Unit,
    retry: () -> Unit,
) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        when {
            player == null && failure == null && poster != null -> {
                Thumbnail(poster.video.image, Modifier.matchParentSize(), poster.disk)
                if (waitingForNetwork && !mini) Text(stringResource(R.string.waiting_network), color = Color.White,
                    modifier = Modifier.background(Color.Black.copy(alpha = .6f)).padding(8.dp))
                else CircularProgressIndicator(Modifier.size(if (mini) 20.dp else 36.dp))
            }
            mini && player == null -> if (failure == null) CircularProgressIndicator(Modifier.size(20.dp))
            failure != null -> Column(
                Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Wrapped lines must stay centered under the title and buttons.
                Text(stringResource(R.string.playback_failed), style = MaterialTheme.typography.titleLarge, color = Color.White,
                    textAlign = TextAlign.Center)
                val reason = failure.reason ?: when (failure.kind) {
                    PlaybackFailure.Kind.RATE_LIMITED -> stringResource(R.string.rate_limit)
                    PlaybackFailure.Kind.ATTESTATION -> stringResource(R.string.session_rejected)
                    PlaybackFailure.Kind.RESTRICTED -> stringResource(R.string.restricted)
                    PlaybackFailure.Kind.DECODER -> stringResource(R.string.decoder_failure)
                    PlaybackFailure.Kind.NETWORK -> stringResource(R.string.network_failure)
                    PlaybackFailure.Kind.UNAVAILABLE -> stringResource(R.string.unavailable)
                    PlaybackFailure.Kind.UPCOMING -> stringResource(R.string.not_started)
                }
                Text(reason, color = Color.LightGray, textAlign = TextAlign.Center)
                if (failure.retryable) {
                    Button(onClick = retry) { Text(stringResource(R.string.retry)) }
                }
                val context = LocalContext.current
                TextButton(onClick = { context.openInYouTube(video) }) { Text(stringResource(R.string.open_in_youtube)) }
                TextButton(onClick = anotherLink) { Text(stringResource(R.string.back), color = Color.White) }
            }
            player == null -> {
                // Recovery looks like any other load. Viewers cannot act on the difference.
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
                    update = { (it.tag as PlayerControls).update(chapters, height, hasNext, mini, full) },
                )
            }
        }
    }
}
