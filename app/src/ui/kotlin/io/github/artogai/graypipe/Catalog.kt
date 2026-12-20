package io.github.artogai.graypipe

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicBoolean

internal val requiresNetwork = false
internal val youtube: VideoCatalog = LocalPlayback

// Fail one media open, then let the test inspect the page before the replacement is ready.
internal object LocalPlayback : VideoCatalog by OfflineCatalog("asset:///player.mp4") {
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
