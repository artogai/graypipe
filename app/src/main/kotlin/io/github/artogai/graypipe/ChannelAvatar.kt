package io.github.artogai.graypipe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.*
import coil3.toBitmap
import io.github.artogai.graypipe.core.Channel
import java.io.IOException
import kotlinx.coroutines.*

// Avatars have a different lifetime from evictable video thumbnails.
internal class AvatarStore(private val context: Context) {
    private fun file(id: String): AtomicFile {
        require(id.matches(Regex("UC[A-Za-z0-9_-]{22}")))
        return AtomicFile(context.noBackupFilesDir.resolve("avatars/$id.png"))
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) { file(id).delete() }

    suspend fun read(channel: Channel, display: (Bitmap) -> Unit) = withContext(Dispatchers.IO) {
        val target = file(channel.id)
        val cached = try { target.openRead().use { BitmapFactory.decodeStream(it) } } catch (_: IOException) { null }
        if (cached != null) {
            display(cached)
            if (System.currentTimeMillis() - target.baseFile.lastModified() < 7 * io.github.artogai.graypipe.core.DAY) {
                return@withContext
            }
        }
        val url = channel.image ?: return@withContext
        val request = ImageRequest.Builder(context).data(url).size(192).allowHardware(false)
            .diskCachePolicy(CachePolicy.DISABLED).build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@withContext
        val bitmap = result.image.toBitmap()
        display(bitmap)
        ensureActive()
        try {
            val out = target.startWrite()
            try {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException()
                target.finishWrite(out)
            } catch (e: IOException) {
                target.failWrite(out)
            }
        } catch (_: IOException) {
            // A full disk must not break the channel sheet.
        }
    }
}

@Composable
internal fun ChannelAvatar(channel: Channel, modifier: Modifier) {
    val app = LocalContext.current.applicationContext as GrayPipeApp
    val bitmap by produceState<Bitmap?>(null, channel.id, channel.image) {
        app.avatars.read(channel) { value = it }
    }
    Box(modifier.background(Color(0xFF27272A)), contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) Image(image.asImageBitmap(), null, Modifier.matchParentSize())
        else Text(channel.title.take(1).uppercase())
    }
}
