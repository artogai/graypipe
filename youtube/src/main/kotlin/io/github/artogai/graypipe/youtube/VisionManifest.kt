package io.github.artogai.graypipe.youtube

import com.metrolist.innertubex.models.YouTubeClient
import io.github.artogai.graypipe.core.Diagnostics
import io.github.artogai.graypipe.core.Extraction
import io.github.artogai.graypipe.core.Extraction.Failure
import io.github.artogai.graypipe.core.VideoId
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

internal fun visionManifest(body: String, id: VideoId, label: String = ""): Extraction {
    val root = Json.parseToJsonElement(body).jsonObject
    val status = root["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.content
    when (status) {
        "OK" -> Unit
        "LOGIN_REQUIRED", "AGE_CHECK_REQUIRED", "CONTENT_CHECK_REQUIRED" -> return Failure.RESTRICTED
        "LIVE_STREAM_OFFLINE" -> return Failure.UPCOMING
        else -> {
            val reason = root["playabilityStatus"]?.jsonObject?.get("reason")?.jsonPrimitive?.content
            Diagnostics.info("extract",
                "${label}manifest refused status=$status reason=${reason?.take(120)}")
            return Failure.NO_STREAM
        }
    }
    val video = root["videoDetails"]?.jsonObject ?: return Failure.NO_STREAM
    if (video["videoId"]?.jsonPrimitive?.content != id.value) return Failure.NO_STREAM
    val streams = root["streamingData"]?.jsonObject ?: return Failure.NO_STREAM
    val url = streams["hlsManifestUrl"]?.jsonPrimitive?.content?.toHttpUrlOrNull() ?: return Failure.NO_STREAM
    if (!url.isHttps || url.port != 443 || !url.host.endsWith(".googlevideo.com") ||
        url.username.isNotEmpty() || url.password.isNotEmpty()
    ) return Failure.NO_STREAM
    val ttl = streams["expiresInSeconds"]?.jsonPrimitive?.longOrNull
    return Extraction.Hls(
        id, YouTubeExtractor.visionOsHls, url.toString(),
        mapOf("User-Agent" to YouTubeClient.VISIONOS.userAgent),
        ttl?.let { Clock.System.now() + it.seconds },
        video["title"]?.jsonPrimitive?.contentOrNull,
        video["author"]?.jsonPrimitive?.contentOrNull,
        live = video["isLive"]?.jsonPrimitive?.booleanOrNull == true,
    )
}
