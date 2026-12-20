package io.github.artogai.graypipe

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicBoolean

/** Dependencies that differ between the online app and the offline UI test build. */
internal object Flavor {
    fun catalog(): VideoCatalog = LocalPlayback
    @Suppress("UNUSED_PARAMETER")
    fun network(context: Context): NetworkMonitor = NetworkMonitor.AlwaysOnline
}

internal val browseCalls = java.util.concurrent.CopyOnWriteArrayList<ChannelTab>()

// Fail one media open, then let the test inspect the page before the replacement is ready.
internal object LocalPlayback : VideoCatalog by OfflineCatalog("asset:///player.mp4", onBrowse = { browseCalls.add(checkNotNull(it.tab)) }) {
    val forbidden = AtomicBoolean()
    @Volatile var refresh: CompletableDeferred<Unit>? = null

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
