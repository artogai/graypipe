package io.github.artogai.graypipe

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicBoolean

/** Dependencies that differ between the online app and the offline UI test build. */
internal object Flavor {
    @Suppress("UNUSED_PARAMETER")
    fun catalog(region: () -> SearchRegion): VideoCatalog = LocalPlayback
    fun network(context: Context): NetworkMonitor {
        media = { context.assets.open("player.mp4").use { it.readBytes() } }
        return NetworkMonitor.AlwaysOnline
    }
}

private lateinit var media: () -> ByteArray

internal val browseCalls = java.util.concurrent.CopyOnWriteArrayList<ChannelTab>()

// Fail one media open, then let the test inspect the page before the replacement is ready.
private val offline = OfflineCatalog("asset:///player.mp4", shortUrl = "asset:///vertical.mp4", onBrowse = { browseCalls.add(checkNotNull(it.tab)) },
    track = { media().let { bytes -> LocalPlayback.cut?.let(bytes::copyOf) ?: bytes } })

internal object LocalPlayback : VideoCatalog by offline {
    val forbidden = AtomicBoolean()
    /** Ends every downloaded track after this many bytes. */
    @Volatile var cut: Int? = null
    @Volatile var refresh: CompletableDeferred<Unit>? = null
    /** Holds extraction until a test completes it. */
    @Volatile var extraction: CompletableDeferred<Unit>? = null

    /** Holds every channel check of a feed refresh until a test completes it. */
    @Volatile var feed: CompletableDeferred<Unit>? = null
    override val subscriptions = ChannelSource { subscription, seed, confirmed ->
        feed?.await()
        offline.subscriptions.load(subscription, seed, confirmed)
    }

    /** Holds every download until a test completes it. */
    @Volatile var download: CompletableDeferred<Unit>? = null

    override suspend fun read(file: MediaFile, from: Long, length: Int): ByteArray {
        download?.await()
        return offline.read(file, from, length)
    }

    val prewarms = java.util.concurrent.atomic.AtomicInteger()

    override suspend fun prewarm() {
        prewarms.incrementAndGet()
    }

    override suspend fun extract(videoId: VideoId, profile: ProfileId, maxHeight: Int): Extraction {
        extraction?.await()
        return offline.extract(videoId, profile, maxHeight)
    }

    override suspend fun invalidateDetails(videoId: VideoId) {
        refresh?.await()
    }
}

@UnstableApi
internal fun progressiveDataSource(context: Context, http: DataSource.Factory, bytes: Long?): DataSource {
    val asset = AssetDataSource(context)
    return object : DataSource by asset {
        override fun open(dataSpec: DataSpec): Long {
            if (LocalPlayback.forbidden.getAndSet(false)) {
                throw HttpDataSource.InvalidResponseCodeException(
                    403, "Forbidden", null, emptyMap(), dataSpec, byteArrayOf(),
                )
            }
            return asset.open(dataSpec)
        }
    }
}
