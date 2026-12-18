package io.github.artogai.graypipe

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.artogai.graypipe.core.*
import io.github.artogai.graypipe.youtube.YouTubeExtractor
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

private const val MAX_HEIGHT = 1080
private val resolver: PlaybackResolver by lazy {
    OrderedPlaybackResolver(YouTubeExtractor(), YouTubeExtractor.playbackProfiles)
}

@UnstableApi
class MainActivity : ComponentActivity() {
    private var video by mutableStateOf<VideoId?>(null)
    private var player by mutableStateOf<ExoPlayer?>(null)
    private var failure by mutableStateOf<String?>(null)
    private var loading: Job? = null
    private var position = 0L
    private var play = true
    private var after: ProfileId? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        if (savedInstanceState == null) {
            video = shared?.let(YouTubeLink::parse)
        } else {
            video = savedInstanceState.getString("video")?.let(::VideoId)
            position = savedInstanceState.getLong("position")
            play = savedInstanceState.getBoolean("play")
            after = savedInstanceState.getString("after")?.let(::ProfileId)
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                BackHandler(enabled = video != null) { select(null) }
                if (video == null) {
                    LinkScreen(shared, ::select)
                } else {
                    PlaybackScreen(player, failure) {
                        after = null
                        load()
                    }
                }
            }
        }
    }

    private fun select(id: VideoId?) {
        if (id == null) release()
        video = id
        position = 0L
        play = true
        after = null
        failure = null
        if (id != null) load()
    }

    override fun onStart() {
        super.onStart()
        if (video != null && failure == null) load()
    }

    private fun load() {
        val id = video ?: return
        release()
        failure = null
        loading = lifecycleScope.launch {
            when (val result = resolver.resolve(id, MAX_HEIGHT, after)) {
                is Extraction.Failure -> failure = result.name
                is Extraction.Source -> startPlayer(result)
            }
        }
    }

    private fun startPlayer(source: Extraction.Source) {
        val current = createPlayer(this, source, MAX_HEIGHT)
        player = current
        current.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // Let Media3 finish dispatching the error before releasing it.
                lifecycleScope.launch {
                    yield()
                    if (player !== current) return@launch
                    val status = error.httpStatus()
                    recover(source, status, status?.let { "HTTP $it" } ?: error.errorCodeName)
                }
            }
        })
        current.seekTo(position)
        current.playWhenReady = play
        current.prepare()
        val progress = PlaybackProgress()
        lifecycleScope.launch {
            while (player === current) {
                delay(1000)
                if (player !== current) break
                val expected = current.playWhenReady &&
                    current.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                    (current.playbackState == Player.STATE_READY || current.playbackState == Player.STATE_BUFFERING)
                if (progress.stalled(SystemClock.elapsedRealtime(), current.currentPosition, expected)) {
                    recover(source, null, "PLAYBACK_STALLED", stalled = true)
                    break
                }
            }
        }
    }

    private fun recover(source: Extraction.Source, status: Int?, message: String, stalled: Boolean = false) {
        if (resolver.canRecover(source, status, stalled)) {
            after = source.profile
            load()
        } else {
            release()
            failure = message
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("video", video?.value)
        outState.putString("after", after?.value)
        outState.putLong("position", player?.currentPosition ?: position)
        outState.putBoolean("play", player?.playWhenReady ?: play)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        release()
        super.onStop()
    }

    private fun release() {
        loading?.cancel()
        player?.let {
            position = it.currentPosition
            play = it.playWhenReady
            player = null
            it.release()
        }
    }
}
