package io.github.artogai.graypipe

import android.content.*
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.media3.common.util.UnstableApi
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.YouTubeLink
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Keeps search results, channel pages and scroll positions across activity recreation. */
internal class BrowserModel : ViewModel() {
    val browser = BrowserState()
}

@UnstableApi
class MainActivity : ComponentActivity(), ServiceConnection {
    private var playback by mutableStateOf<PlaybackService?>(null)
    private var shared: String? = null
    private var mini by mutableStateOf(false)
    private val model: BrowserModel by viewModels()
    private val browser get() = model.browser
    private val subscriptions get() = graph.subscriptions
    private val video get() = playback?.playback?.state?.value?.video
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
        YouTubeLink.find(url)?.let(::select)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        val service = (binder as PlaybackService.LocalBinder).playback
        playback = service
        service.visible = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        val state = pending
        pending = null
        if (state != null) service.restore(state)
        else shared?.let(YouTubeLink::find)?.let { if (it != video) service.select(it) }
        if (video == null) subscriptions.refresh()
        systemBars()
    }

    override fun onServiceDisconnected(name: ComponentName) {
        playback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        shared = link(intent)
        if (savedInstanceState == null) shared?.let(browser::receive)
        mini = savedInstanceState?.getBoolean("mini") == true
        pending = savedInstanceState
        bindService(Intent(this, PlaybackService::class.java).setAction(PlaybackService.LOCAL), this, BIND_AUTO_CREATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = androidx.compose.ui.res.colorResource(R.color.playback_red),
                onPrimary = androidx.compose.ui.graphics.Color.Black,
                surface = androidx.compose.ui.graphics.Color(0xFF121214),
            )) {
                val service = playback ?: return@MaterialTheme
                // Read only the video here. The watch screen observes the rest of the playback state.
                // Collect a mapped flow: collecting the whole state here, even behind derivedStateOf,
                // left the paused surface black after rotation (rotationKeepsSeekBarVisibleAndTouchable).
                val video by remember(service) { service.playback.state.map { it.video }.distinctUntilChanged() }
                    .collectAsState(service.playback.state.value.video)
                BackHandler(enabled = video != null && !mini, onBack = ::back)
                val content = @Composable { Browser(browser, graph.catalog.search, subscriptions, ::select) }
                if (video == null) content()
                else WatchScreen(service.playback, mini, content, ::select,
                    visit = { browser.visit(it); minimize() },
                    minimize = ::minimize, expand = { mini = false; systemBars() },
                    close = { select(null) },
                ) { view, player ->
                    PlayerControls(view, window, player, service.playback, graph.catalog, ::back, ::minimize, ::rotate).also {
                        val surface = java.lang.ref.WeakReference(view)
                        service.detachView = { surface.get()?.player = null }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("mini", mini)
        playback?.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        unbindService(this)
        super.onDestroy()
    }

    private fun minimize() {
        if (mini || video == null) return
        mini = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (!browser.searching && browser.channel == null) subscriptions.refresh()
        systemBars()
    }

    private fun select(id: VideoId?) {
        if (playback != null) shared = null
        val returningHome = !mini && id == null && video != null && !browser.searching && browser.channel == null
        val resume = mini && id != null && id == video
        mini = false
        if (!resume) playback?.select(id)
        if (returningHome) subscriptions.refresh()
        systemBars()
    }

    override fun onStart() {
        super.onStart()
        playback?.visible = true
        subscriptions.start(checkFeed = playback != null && video == null)
        systemBars()
    }

    override fun onStop() {
        playback?.visible = false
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
        if (landscape() && !mini && video != null) bars.hide(WindowInsetsCompat.Type.systemBars())
        else bars.show(WindowInsetsCompat.Type.systemBars())
    }
}
