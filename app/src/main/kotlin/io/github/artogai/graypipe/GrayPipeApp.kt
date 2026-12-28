package io.github.artogai.graypipe

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import okio.Path.Companion.toOkioPath
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.artogai.graypipe.youtube.BrowserIdentity
import io.github.artogai.graypipe.core.*
import io.github.artogai.graypipe.storage.*
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class GrayPipeApp : Application(), SingletonImageLoader.Factory {
    internal val graph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        AppDiagnostics.install(this)
        // A download does not outlive the process, but its unfinished files do.
        downloadParts.deleteRecursively()
        val start = System.currentTimeMillis() / 1000
        thread {
            // Version 0.1.0 showed a notification while the feed refreshed.
            getSystemService(NotificationManager::class.java).deleteNotificationChannel("feed")
            clearHalfJoined(before = start)
        }
    }

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        // Thumbnails and avatars present the same browser as Atom feeds, not "okhttp/…".
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = {
                okhttp3.OkHttpClient.Builder().addInterceptor(BrowserIdentity.interceptor).build()
            }))
        }
        .diskCache {
            DiskCache.Builder().directory(cacheDir.resolve("feed-images").toOkioPath())
                .maxSizeBytes(150L * 1024 * 1024).build()
        }.build()
}

/** Application-wide dependencies. Activities and services read them through [graph]. */
internal class AppGraph(app: Application) {
    val settings = SettingsStore(app)
    val catalog = Flavor.catalog { settings.value.region }
    val network = Flavor.network(app)
    // Demotions apply across videos for the lifetime of the process.
    val profileHistory = ProfileHistory()
    val avatars = AvatarStore(app)
    val downloads by lazy { Downloads(app, catalog, network) }
    val subscriptions by lazy {
        val database = Room.databaseBuilder<SubscriptionDatabase>(app, "subscriptions.db")
            .setDriver(BundledSQLiteDriver()).build()
        SubscriptionModel(RoomSubscriptions(database), catalog.subscriptions, avatars, app,
            settings.current.map { it.region }.distinctUntilChanged())
    }
}

internal val Context.graph get() = (applicationContext as GrayPipeApp).graph

internal class SubscriptionModel(
    private val store: SubscriptionStore,
    source: ChannelSource,
    private val avatars: AvatarStore,
    private val app: Application,
    region: Flow<SearchRegion>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sync = SubscriptionRefresh(store, source)
    val progress = sync.state
    val channels = store.channels.map { rows -> rows.map { it.channel } }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), null)
    // Format rows off the main thread. The feed re-enters composition when a minimize drag starts.
    val videos = store.videos.conflate().combine(region) { rows, chosen -> feedRows(rows, System.currentTimeMillis(), chosen.russian) }.flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), null)
    val message = MutableStateFlow<Int?>(null)
    private var worker: Job? = null
    private var foreground = false
    private val newChannels = mutableMapOf<String, List<SearchVideo>>()

    init {
        scope.launch {
            progress.map { it != null }.distinctUntilChanged().collect { active ->
                if (active && foreground) FeedJob.schedule(app)
            }
        }
    }

    fun start(checkFeed: Boolean) {
        foreground = true
        if (!checkFeed) return
        val previous = worker
        if (previous?.isCancelled == true && !previous.isCompleted) {
            scope.launch { previous.join(); refresh() }
        } else refresh()
    }

    fun stop() {
        foreground = false
        // Android may have stopped the job while the app was open.
        if (progress.value != null) FeedJob.keep(app)
    }

    /** A refresh that the viewer can see goes on. */
    fun stopHiddenRefresh() {
        if (!foreground) worker?.cancel()
    }

    fun refresh(manual: Boolean = false) {
        if (!foreground || worker?.isCompleted == false) return
        worker = scope.launch(Dispatchers.Main) {
            try {
                do {
                    val seeds = newChannels.toMap()
                    newChannels.clear()
                    sync.refresh(manual && seeds.isEmpty(), seeds)
                } while (newChannels.isNotEmpty() && foreground)
            } catch (e: SearchFailure) {
                // Keep cached results visible. The coordinator backs off before retrying.
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.error("storage", "Subscription storage failed", e)
                message.value = R.string.storage_error
            }
        }
    }

    fun follow(items: List<Channel>, seed: List<SearchVideo> = emptyList()) {
        scope.launch {
            try {
                if (store.follow(items) > 0) {
                    items.forEach { newChannels[it.id] = seed }
                    refresh()
                }
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.error("storage", "Subscription storage failed", e)
                message.value = R.string.storage_error
            }
        }
    }

    fun unfollow(id: String) {
        scope.launch {
            try {
                newChannels.remove(id)
                store.unfollow(id)
                avatars.remove(id)
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.error("storage", "Subscription storage failed", e)
                message.value = R.string.storage_error
            }
        }
    }
}
