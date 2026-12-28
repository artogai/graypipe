package io.github.artogai.graypipe

import android.content.*
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import android.view.OrientationEventListener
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
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import io.github.artogai.graypipe.core.Channel
import io.github.artogai.graypipe.core.LinkTarget
import io.github.artogai.graypipe.core.Playlist
import io.github.artogai.graypipe.core.SearchFailure
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.YouTubeLink
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps search results, channel pages and scroll positions across activity recreation. */
internal class BrowserModel : ViewModel() {
    val browser = BrowserState()
}

@UnstableApi
class MainActivity : ComponentActivity(), ServiceConnection {
    internal var playback by mutableStateOf<PlaybackService?>(null)
        private set
    private var shared: String? = null
    private var mini by mutableStateOf(false)
    /** Fullscreen without turning the phone, for a vertical video. */
    private var tall by mutableStateOf(false)
    /** The video whose download options are open. */
    private var downloading by mutableStateOf<VideoId?>(null)
    private val model: BrowserModel by viewModels()
    private val browser get() = model.browser
    private val subscriptions get() = graph.subscriptions
    private val video get() = playback?.playback?.state?.value?.video
    private var pending: Bundle? = null
    private var resolving: Job? = null

    private fun link(intent: Intent) = when {
        // Recents sends the link again that once started the app. The player may be at another video by now.
        intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 -> null
        intent.action == Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
        intent.action == Intent.ACTION_VIEW -> intent.dataString
        else -> null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == PlaybackService.EXPAND) {
            if (mini && video != null) expand()
            return
        }
        val url = link(intent) ?: return
        setIntent(intent)
        shared = url
        browser.receive(url)
        pending = null
        openShared(url)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        val service = (binder as PlaybackService.LocalBinder).playback
        playback = service
        service.visible = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        val state = pending
        pending = null
        if (state != null) service.restore(state)
        else shared?.let { if (video == null || YouTubeLink.find(it)?.video != video) openShared(it) }
        if (video == null) {
            subscriptions.refresh()
            // A video that is already opening loads the same things itself.
            lifecycleScope.launch { graph.catalog.prewarm() }
        }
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
        tall = savedInstanceState?.getBoolean("tall") == true
        pending = savedInstanceState
        bindService(Intent(this, PlaybackService::class.java).setAction(PlaybackService.LOCAL), this, BIND_AUTO_CREATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = androidx.compose.ui.res.colorResource(R.color.playback_red),
                onPrimary = androidx.compose.ui.graphics.Color.Black,
                surface = androidx.compose.ui.graphics.Color(0xFF121214),
            )) {
                val settings by graph.settings.current.collectAsState()
                val service = playback ?: return@MaterialTheme
                // Read only the video here. The watch screen observes the rest of the playback state.
                // Collect a mapped flow: collecting the whole state here, even behind derivedStateOf,
                // left the paused surface black after rotation (rotationKeepsSeekBarVisibleAndTouchable).
                val video by remember(service) { service.playback.state.map { it.video }.distinctUntilChanged() }
                    .collectAsState(service.playback.state.value.video)
                BackHandler(enabled = video != null && !mini, onBack = ::back)
                val content = @Composable { Browser(browser, graph.catalog.search, subscriptions, service.playback, ::play) { open(it, "link") } }
                CompositionLocalProvider(LocalSettings provides settings) {
                    if (video == null) content()
                    else WatchScreen(service.playback, graph.catalog.comments, mini, tall, content, ::play,
                        visit = { browser.visit(it); minimize() },
                        openQueue = { browser.visit(it as PlaylistState); minimize() },
                        openLink = { open(it, "link") },
                        minimize = ::minimize, expand = ::expand,
                        close = ::closeVideo,
                    ) { view, player ->
                        PlayerControls(view, window, player, service.playback, graph.catalog, ::back, ::minimize, ::fullscreen, ::leaveTall,
                            if (canDownload) { id -> downloading = id } else null).also {
                            val surface = java.lang.ref.WeakReference(view)
                            service.detachView = { surface.get()?.player = null }
                        }
                    }
                    downloading?.let { id ->
                        DownloadDialog(id, graph.catalog, { title, option -> graph.downloads.add(id, title, option) }) { downloading = null }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("mini", mini)
        outState.putBoolean("tall", tall)
        playback?.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        unbindService(this)
        super.onDestroy()
    }

    private fun expand() {
        mini = false
        systemBars()
    }

    private fun minimize() {
        if (mini || video == null) return
        mini = true
        tall = false
        unlock()
        if (browser.home) subscriptions.refresh()
        systemBars()
    }

    /** Closes the video, as the mini-player's close button does. */
    internal fun closeVideo() = select(null, "user")

    private fun play(id: VideoId) {
        val row = OpenedRow.last?.video?.id == id
        val watching = video != null && !mini
        val origin = when {
            watching && row -> "recommended"
            watching -> "comment"
            !row -> "link"
            browser.playlist != null -> "playlist"
            browser.channel != null -> "channel"
            browser.searching -> "search"
            else -> "feed"
        }
        select(id, origin, browser.playlist?.queue.takeIf { origin == "playlist" })
    }

    /** The browser explains a link that cannot open, so the player must not cover it. */
    private fun openShared(url: String) {
        // Too early: onServiceConnected calls again.
        if (playback == null) return
        YouTubeLink.find(url)?.let { open(it, "sharedLink") } ?: minimize()
    }

    /** A video starts at once and joins its playlist when that has loaded. A playlist alone opens as a list. */
    private fun open(link: LinkTarget, origin: String) {
        resolving?.cancel()
        link.channel?.let { return openChannel(it) }
        val queue = link.playlist?.let {
            playback?.playback?.state?.value.playlist(Playlist(it, "", null, null, null), graph.catalog.search)
        }
        if (link.video != null) select(link.video, origin, queue, link.short)
        else if (queue != null) {
            shared = null
            browser.visit(queue)
            minimize()
        }
    }

    private fun openChannel(channel: String) {
        shared = null
        fun show(id: String) {
            browser.visit(Channel(id, ""))
            minimize()
        }
        if (YouTubeLink.isChannelId(channel)) return show(channel)
        // Do not cover a page that the viewer opened, or left, in the meantime.
        val place = browser.place
        resolving = lifecycleScope.launch {
            val id = try { graph.catalog.search.channelId(channel) } catch (_: SearchFailure) { null }
            if (browser.place != place) return@launch
            if (id != null) show(id)
            else if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) openInBrowser(YouTubeLink.channelUrl(channel))
        }
    }

    /** [origin] is where the video was opened from or who closed it, for the log. */
    private fun select(id: VideoId?, origin: String, queue: PlaylistState? = null, short: Boolean = false) {
        resolving?.cancel()
        if (id == null) unlock()
        if (playback != null) shared = null
        val returningHome = !mini && id == null && video != null && browser.home
        // The video of the page goes on when a link puts it into a playlist.
        val resume = id != null && id == video && (mini || queue != null && playback?.playback?.state?.value?.failure == null)
        mini = false
        tall = false
        val row = OpenedRow.last?.video?.takeIf { it.id == id }
        if (!resume) playback?.select(id, origin, row, queue, short || row?.short == true)
        else if (queue != null) playback?.playback?.follow(queue)
        if (returningHome) subscriptions.refresh()
        systemBars()
    }

    override fun onStart() {
        super.onStart()
        playback?.visible = true
        if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT ||
            requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) lock(requestedOrientation)
        subscriptions.start(checkFeed = playback != null && video == null)
        systemBars()
    }

    override fun onStop() {
        turned.disable()
        held = OrientationEventListener.ORIENTATION_UNKNOWN
        playback?.visible = false
        subscriptions.stop()
        super.onStop()
    }

    private fun landscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /**
     * The fullscreen button and Back lock the orientation, then release it once the phone is
     * turned to match, as YouTube does. Rotating the phone afterwards enters or leaves fullscreen
     * again. With auto-rotate off the lock stays until the video is minimized or closed.
     */
    private val turned by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                held = degrees
                releaseIfHeld()
            }
        }
    }

    // A still phone reports no further readings, so check the last one when the lock changes.
    private var held = OrientationEventListener.ORIENTATION_UNKNOWN

    private fun releaseIfHeld() {
        val degrees = held
        if (degrees == OrientationEventListener.ORIENTATION_UNKNOWN) return
        val upright = degrees <= 25 || degrees >= 335
        val sideways = degrees in 65..115 || degrees in 245..295
        val matches = when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> upright
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> sideways
            else -> false
        }
        if (matches && autoRotate()) unlock()
    }

    private fun autoRotate() =
        Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

    private fun lock(orientation: Int) {
        requestedOrientation = orientation
        if (turned.canDetectOrientation()) turned.enable()
        releaseIfHeld()
    }

    private fun unlock() {
        turned.disable()
        held = OrientationEventListener.ORIENTATION_UNKNOWN
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    /** The fullscreen button. A vertical video would only get smaller on a turned screen. */
    private fun fullscreen(vertical: Boolean) {
        when {
            landscape() -> {
                tall = false
                lock(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT)
            }
            tall -> leaveTall()
            vertical -> {
                tall = true
                systemBars()
            }
            else -> lock(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        }
    }

    private fun leaveTall() {
        if (!tall) return
        tall = false
        systemBars()
    }

    // Back leaves fullscreen first, then minimizes like YouTube and NewPipe. Close stays on the mini-player.
    // Large screens, multi-window and freeform windows ignore orientation requests. If an earlier
    // portrait request left the window landscape, Back minimizes instead of asking again.
    private fun back() {
        if (landscape() && requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT) {
            tall = false
            lock(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT)
        } else if (tall && !landscape()) leaveTall()
        else minimize()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        systemBars()
    }

    private fun systemBars() {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if ((landscape() || tall) && !mini && video != null) bars.hide(WindowInsetsCompat.Type.systemBars())
        else bars.show(WindowInsetsCompat.Type.systemBars())
    }
}
