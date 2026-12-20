package io.github.artogai.graypipe

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.AtomicFile
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.network.HttpException
import coil3.request.*
import coil3.toBitmap
import io.github.artogai.graypipe.core.Channel
import io.github.artogai.graypipe.core.DAY
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*

// Avatars have a different lifetime from evictable video thumbnails.
internal class AvatarStore(private val context: Context) {
    // Bumped on each write so the memory cache never serves a replaced image.
    private val versions = ConcurrentHashMap<String, Int>()
    // URLs the server refused. Scrolling the channel sheet must not request them again and again.
    private val refused = ConcurrentHashMap<String, Long>()

    private fun folder() = context.noBackupFilesDir.resolve("avatars")

    fun file(id: String): File {
        require(id.matches(Regex("UC[A-Za-z0-9_-]{22}")))
        return folder().resolve("$id.webp")
    }

    fun cacheKey(id: String) = "avatar:$id:${versions[id] ?: 0}"

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        AtomicFile(file(id)).delete()
        folder().resolve("$id.png").delete()
        versions.merge(id, 1, Int::plus)
    }

    /** Download a missing or week-old avatar. Returns true when the stored image changed. */
    suspend fun refresh(channel: Channel): Boolean = withContext(Dispatchers.IO) {
        val target = file(channel.id)
        if (System.currentTimeMillis() - target.lastModified() < 7 * DAY) return@withContext false
        // Version 1 stored lossless PNG files.
        folder().resolve("${channel.id}.png").delete()
        val url = channel.image ?: return@withContext false
        if (refused[url]?.let { System.currentTimeMillis() - it < DAY } == true) return@withContext false
        val request = ImageRequest.Builder(context).data(url).size(192).allowHardware(false)
            .diskCachePolicy(CachePolicy.DISABLED).memoryCachePolicy(CachePolicy.DISABLED).build()
        val result = when (val outcome = SingletonImageLoader.get(context).execute(request)) {
            is SuccessResult -> outcome
            is ErrorResult -> {
                // Network failures are cheap and transient. An HTTP error repeats until the URL changes.
                if (outcome.throwable is HttpException) refused[url] = System.currentTimeMillis()
                return@withContext false
            }
        }
        val bitmap = result.image.toBitmap()
        ensureActive()
        val file = AtomicFile(target)
        try {
            target.parentFile?.mkdirs()
            val out = file.startWrite()
            try {
                @Suppress("DEPRECATION")
                val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                if (!bitmap.compress(format, 85, out)) throw IOException()
                file.finishWrite(out)
            } catch (e: IOException) {
                file.failWrite(out)
                return@withContext false
            }
        } catch (_: IOException) {
            // A full disk must not break the channel sheet.
            return@withContext false
        }
        versions.merge(channel.id, 1, Int::plus)
        true
    }
}

@Composable
internal fun ChannelAvatar(channel: Channel, modifier: Modifier) {
    val context = LocalContext.current
    val avatars = context.graph.avatars
    var key by remember(channel.id) { mutableStateOf(avatars.cacheKey(channel.id)) }
    LaunchedEffect(channel.id, channel.image) {
        if (avatars.refresh(channel)) key = avatars.cacheKey(channel.id)
    }
    // The letter stays visible underneath while the file loads or when it is missing.
    Box(modifier.background(Color(0xFF27272A)), contentAlignment = Alignment.Center) {
        Text(channel.title.take(1).uppercase())
        val request = remember(key) {
            ImageRequest.Builder(context).data(avatars.file(channel.id)).memoryCacheKey(key)
                .diskCachePolicy(CachePolicy.DISABLED).build()
        }
        AsyncImage(request, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}
