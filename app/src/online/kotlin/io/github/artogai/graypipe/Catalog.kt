package io.github.artogai.graypipe

import android.content.Context
import android.net.ConnectivityManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import io.github.artogai.graypipe.core.NetworkMonitor
import io.github.artogai.graypipe.core.SearchRegion
import io.github.artogai.graypipe.core.VideoCatalog
import io.github.artogai.graypipe.youtube.YouTubeExtractor

/** Dependencies that differ between the online app and the offline UI test build. */
internal object Flavor {
    fun catalog(region: () -> SearchRegion): VideoCatalog =
        YouTubeExtractor(region, av1 = android.os.Build.VERSION.SDK_INT >= 34)
    fun network(context: Context): NetworkMonitor =
        AndroidNetwork(checkNotNull(context.getSystemService(ConnectivityManager::class.java)))
}

@UnstableApi
internal fun progressiveDataSource(context: Context, http: DataSource.Factory, bytes: Long?): DataSource {
    val upstream = http.createDataSource()
    return if (bytes != null && bytes > 0) RangeDataSource(upstream, bytes) else upstream
}
