package io.github.artogai.graypipe

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import io.github.artogai.graypipe.core.VideoCatalog
import io.github.artogai.graypipe.youtube.YouTubeExtractor

internal val youtube: VideoCatalog by lazy { YouTubeExtractor() }
internal val requiresNetwork = true

@UnstableApi
internal fun progressiveDataSource(context: Context, http: DataSource.Factory, bytes: Long?): DataSource {
    val upstream = http.createDataSource()
    return if (bytes != null && bytes > 0) RangeDataSource(upstream, bytes) else upstream
}
