package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.selectBestAudioFormat
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.response.PlayerResponse
import io.github.artogai.graypipe.core.AudioTrack
import io.github.artogai.graypipe.core.VideoId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

private val playerJson = Json { ignoreUnknownKeys = true }

internal fun parseAudioTracks(root: JsonObject, videoId: VideoId): List<AudioTrack> {
    val response = playerJson.decodeFromJsonElement<PlayerResponse>(root)
    if (response.videoDetails?.videoId != videoId.value || response.playabilityStatus.status != "OK") {
        return emptyList()
    }
    val streams = response.streamingData ?: return emptyList()
    val expiry = Clock.System.now() + (streams.expiresInSeconds ?: 300).seconds
    val headers = mapOf("User-Agent" to YouTubeClient.VISIONOS.userAgent)
    val audio = streams.adaptiveFormats.filter { it.isAudio && !it.audioTrack?.id.isNullOrBlank() }
    // The library prefers the original over a default dub. Mark the track it would play.
    val original = selectBestAudioFormat(audio, AudioQuality.HIGH)?.audioTrack?.id
    return audio.groupBy { it.audioTrack!!.id!! }
        .mapNotNull { (id, formats) ->
            val format = selectBestAudioFormat(formats, AudioQuality.HIGH) ?: return@mapNotNull null
            val url = format.url?.toHttpUrlOrNull() ?: return@mapNotNull null
            if (!url.isHttps || url.port != 443 || !url.host.endsWith(".googlevideo.com")) return@mapNotNull null
            AudioTrack(id, format.audioTrack?.displayName ?: id, url.toString(), format.contentLength, headers, expiry,
                original = id == original)
        }.sortedBy { it.name }
}
