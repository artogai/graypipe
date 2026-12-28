package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.selectBestAudioFormat
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.response.PlayerResponse
import io.github.artogai.graypipe.core.*
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private typealias Format = PlayerResponse.StreamingData.Format

private fun Format.file(): MediaFile? {
    val address = url?.toHttpUrlOrNull() ?: return null
    if (!address.isHttps || address.port != 443 || !address.host.endsWith(".googlevideo.com")) return null
    return MediaFile(itag, address.toString(), contentLength?.takeIf { it > 0 } ?: return null)
}

private fun Format.type() = mimeType.substringBefore(';')
private fun Format.codec() = mimeType.substringAfter("codecs=\"", "").substringBefore('"')
private fun Format.kbps() = ((averageBitrate ?: bitrate) + 500) / 1000

private val decoder = Json { ignoreUnknownKeys = true }

/**
 * What can be saved as a file. H.264 plays almost everywhere but ends at 1080p. Above that AV1 fits into the same MP4
 * if Android can write it ([av1]). Otherwise VP9 comes with Opus in WebM.
 */
internal fun parseDownloads(root: JsonObject, id: VideoId, av1: Boolean): DownloadOptions? {
    val response = decoder.decodeFromJsonElement<PlayerResponse>(root)
    val details = response.videoDetails?.takeIf { it.videoId == id.value } ?: return null
    if (response.playabilityStatus.status != "OK") return null
    val formats = response.streamingData?.adaptiveFormats.orEmpty().filter { it.file() != null }
    val (sounds, pictures) = formats.partition { it.isAudio }
    // Dubs share the itags of the original, which the library prefers.
    val plain = sounds.filter { !it.isDrc }
    val original = selectBestAudioFormat(plain, AudioQuality.HIGH)?.audioTrack?.id
    val tracks = plain.filter { it.audioTrack?.id == original }.sortedByDescending { it.kbps() }
    val aac = tracks.filter { it.type() == "audio/mp4" && it.codec().startsWith("mp4a") }
    val opus = tracks.filter { it.type() == "audio/webm" && it.codec() == "opus" }

    // The first kind that a quality has wins. HDR is left out, because it looks washed out on other screens.
    fun kind(codec: String) = when {
        codec.startsWith("avc1") -> 0
        av1 && codec.startsWith("av01") && codec.split('.').getOrNull(3) == "08" -> 1
        codec == "vp9" || codec.startsWith("vp09.00") -> 2
        else -> null
    }
    val videos = pictures.filter { (it.width ?: 0) > 0 && (it.height ?: 0) > 0 && kind(it.codec()) != null }
        .groupBy { qualityStep(it.width!!, it.height!!) }.toSortedMap(reverseOrder())
        .mapNotNull { (quality, same) ->
            val best = same.minWith(compareBy<Format> { kind(it.codec()) }.thenByDescending { it.bitrate })
            val webm = kind(best.codec()) == 2
            val sound = (if (webm) opus else aac).firstOrNull() ?: return@mapNotNull null
            DownloadOption(if (webm) FileType.WEBM else FileType.MP4, best.file(), sound.file()!!, quality, sound.kbps())
        }
    return DownloadOptions(details.title.orEmpty(), videos,
        aac.map { DownloadOption(FileType.M4A, null, it.file()!!, null, it.kbps()) } +
            opus.map { DownloadOption(FileType.OGG, null, it.file()!!, null, it.kbps()) })
}

/** Reads one range. YouTube answers 403 or 410 for a link that expired or that it refuses. */
internal suspend fun readRange(http: HttpClient, file: MediaFile, from: Long, length: Int): ByteArray = try {
    http.prepareGet(file.url) {
        header("User-Agent", YouTubeClient.VISIONOS.userAgent)
        header("Range", "bytes=$from-${from + length - 1}")
        // Enough for a very slow mobile connection. One that gives nothing ends after the socket timeout.
        timeout { requestTimeoutMillis = 300_000 }
    }.execute { response ->
        when (val status = response.status.value) {
            206 -> Unit
            in 500..599, 408, 429 -> throw DownloadFailure(DownloadProblem.CONNECTION, status = status)
            else -> throw DownloadFailure(DownloadProblem.ACCESS, status = status)
        }
        val bytes = response.bodyAsChannel().readBuffer(length + 1L).readByteArray()
        if (bytes.size != length) throw DownloadFailure(DownloadProblem.CONNECTION)
        bytes
    }
} catch (e: CancellationException) {
    // A timeout of the client is not a cancelled download.
    currentCoroutineContext().ensureActive()
    throw DownloadFailure(DownloadProblem.CONNECTION, e)
} catch (e: DownloadFailure) {
    throw e
} catch (e: Exception) {
    throw DownloadFailure(DownloadProblem.CONNECTION, e)
}
