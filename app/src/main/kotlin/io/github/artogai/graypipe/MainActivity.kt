package io.github.artogai.graypipe

import android.content.*
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.YouTubeLink

@UnstableApi
class MainActivity : ComponentActivity(), ServiceConnection {
    private var playback by mutableStateOf<PlaybackService?>(null)
    private var shared: String? = null
    private val browser = BrowserState()
    private val subscriptions get() = (application as GrayPipeApp).subscriptions
    private var pending: Bundle? = null

    private fun link(intent: Intent) = when (intent.action) {
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
        Intent.ACTION_VIEW -> intent.dataString
        else -> null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = link(intent) ?: return
        setIntent(intent)
        shared = url
        browser.receive(url)
        pending = null
        YouTubeLink.parse(url)?.let(::select)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        val service = (binder as PlaybackService.LocalBinder).playback
        playback = service
        val state = pending
        pending = null
        if (state != null) service.restore(state)
        else shared?.let(YouTubeLink::parse)?.let { if (it != service.video) service.select(it) }
        if (service.video == null) subscriptions.refresh()
        systemBars()
    }

    override fun onServiceDisconnected(name: ComponentName) {
        playback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shared = link(intent)
        if (savedInstanceState == null) shared?.let(browser::receive)
        pending = savedInstanceState
        bindService(Intent(this, PlaybackService::class.java).setAction(PlaybackService.LOCAL), this, BIND_AUTO_CREATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = androidx.compose.ui.res.colorResource(R.color.playback_red),
                onPrimary = androidx.compose.ui.graphics.Color.Black,
                surface = androidx.compose.ui.graphics.Color(0xFF121214),
            )) {
                val service = playback ?: return@MaterialTheme
                BackHandler(enabled = service.video != null, onBack = ::back)
                if (service.video == null) {
                    Browser(browser, youtube.search, subscriptions, ::select)
                } else {
                    PlaybackScreen(service.player, service.failure, service.waitingForNetwork, service.chapters, service.height,
                        { view, player ->
                            PlayerControls(view, window, player, { service.source }, service::quality,
                                youtube, service.subtitles, service::audio, ::back, ::rotate) { service.speed = it }
                        }, { select(null) }, service::retry)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        playback?.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        unbindService(this)
        super.onDestroy()
    }

    private fun select(id: VideoId?) {
        if (playback != null) shared = null
        val returningHome = id == null && playback?.video != null && !browser.searching && browser.channel == null
        playback?.select(id)
        if (returningHome) subscriptions.refresh()
        systemBars()
    }

    override fun onStart() {
        super.onStart()
        subscriptions.start(checkFeed = playback?.let { it.video == null } == true)
        systemBars()
    }

    override fun onStop() {
        subscriptions.stop()
        super.onStop()
    }

    private fun landscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun rotate() {
        requestedOrientation = if (landscape()) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun back() {
        if (landscape() && requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) rotate()
        else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            select(null)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        systemBars()
    }

    private fun systemBars() {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (landscape() && playback?.video != null) bars.hide(WindowInsetsCompat.Type.systemBars())
        else bars.show(WindowInsetsCompat.Type.systemBars())
    }
}
