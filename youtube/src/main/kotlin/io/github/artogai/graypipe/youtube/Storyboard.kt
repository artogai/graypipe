package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.PreviewGrid
import io.github.artogai.graypipe.core.Storyboard
import io.github.artogai.graypipe.core.VideoId
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.*
import kotlinx.io.readByteArray
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.abs

/** Download one preview sheet. Missing, oversized or slow images yield null. */
internal suspend fun fetchImage(http: HttpClient, url: String, maxBytes: Int = 1_000_000, timeoutMs: Long = 3_500) =
    withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(timeoutMs) {
                http.prepareGet(url).execute { response ->
                    if (response.status.value != 200) return@execute null
                    response.bodyAsChannel().readBuffer(maxBytes + 1L).readByteArray().takeIf { it.size in 1..maxBytes }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

internal fun parseStoryboard(
    root: JsonObject,
    videoId: VideoId,
    fetch: suspend (String) -> ByteArray?,
): Storyboard? {
    if (root["videoDetails"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content != videoId.value) return null
    val spec = root["storyboards"]?.jsonObject?.get("playerStoryboardSpecRenderer")
        ?.jsonObject?.get("spec")?.jsonPrimitive?.content ?: return null
    val seconds = root["videoDetails"]?.jsonObject?.get("lengthSeconds")?.jsonPrimitive?.intOrNull
    return parseSpec(spec, (seconds ?: 0) * 1000L, fetch)
}

internal fun parseSpec(spec: String, durationMs: Long, fetch: suspend (String) -> ByteArray?): Storyboard? {
    val parts = spec.split('|')
    var overview: PreviewGrid? = null
    val detail = parts.drop(1).mapIndexedNotNull { level, entry ->
        val fields = entry.split('#')
        if (fields.size != 8) return@mapIndexedNotNull null
        val values = fields.take(5).map {
            it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return@mapIndexedNotNull null
        }
        val (width, height, count, columns, rows) = values
        if (width > 640 || height > 640 || columns > 32 || rows > 32 ||
            width * height * columns * rows > 2_000_000
        ) return@mapIndexedNotNull null
        // A zero interval describes the single overview sheet covering the full video.
        val interval = fields[5].toLongOrNull() ?: return@mapIndexedNotNull null
        val step = if (interval == 0L && count <= columns * rows) durationMs / count else interval
        if (step <= 0) return@mapIndexedNotNull null
        val base = parts.first().replace("\$L", level.toString()).replace("\$N", fields[6])
        val url = base.replace("\$M", "0").toHttpUrlOrNull() ?: return@mapIndexedNotNull null
        if (!url.isHttps || url.port != 443 || !url.host.endsWith(".ytimg.com")) return@mapIndexedNotNull null
        val template = base + (if ('?' in base) "&" else "?") + "sigh=" + fields[7]
        val grid = PreviewGrid(width, height, count, columns, rows, step) { sheet ->
            if (sheet in 0..(count - 1) / (columns * rows)) fetch(template.replace("\$M", sheet.toString()))
            else null
        }
        if (interval == 0L) {
            overview = grid
            null
        } else grid
    }.minByOrNull { abs(it.width - 160) }
    return if (detail != null) Storyboard(detail, overview)
    else overview?.let { Storyboard(it, it) }
}
