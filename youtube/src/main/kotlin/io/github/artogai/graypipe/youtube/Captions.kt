package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.Caption
import io.github.artogai.graypipe.core.CaptionTrack
import io.github.artogai.graypipe.core.VideoId
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun parseCaptionTracks(
    body: String, video: VideoId, fetch: suspend (String) -> List<Caption>?,
): List<CaptionTrack>? {
    val root = Json.parseToJsonElement(body).jsonObject
    if (root["videoDetails"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content != video.value) return null
    val tracks = root["captions"]?.jsonObject?.get("playerCaptionsTracklistRenderer")
        ?.jsonObject?.get("captionTracks")?.jsonArray ?: return emptyList()
    return tracks.mapNotNull { item ->
        val track = item as? JsonObject ?: return@mapNotNull null
        val url = track["baseUrl"]?.jsonPrimitive?.contentOrNull?.toHttpUrlOrNull() ?: return@mapNotNull null
        if (!url.isHttps || url.port != 443 || url.host !in setOf("www.youtube.com", "youtube.com") ||
            url.encodedPath != "/api/timedtext") return@mapNotNull null
        val language = track["languageCode"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val name = track["name"] as? JsonObject
        val label = name?.get("simpleText")?.jsonPrimitive?.contentOrNull
            ?: name?.get("runs")?.jsonArray?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.content.orEmpty() }
        val automatic = track["kind"]?.jsonPrimitive?.contentOrNull == "asr"
        val id = track["vssId"]?.jsonPrimitive?.contentOrNull ?: "$language-$automatic"
        CaptionTrack(id, label?.takeIf { it.isNotBlank() } ?: language, automatic) {
            fetch(url.newBuilder().setQueryParameter("fmt", "json3").build().toString())
        }
    }.distinctBy { it.id }
}

internal fun parseCaptions(body: String): List<Caption> {
    val events = Json.parseToJsonElement(body).jsonObject["events"]?.jsonArray ?: return emptyList()
    return events.mapNotNull { item ->
        val event = item as? JsonObject ?: return@mapNotNull null
        val start = event["tStartMs"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
        val duration = event["dDurationMs"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
        if (start < 0 || duration <= 0 || start > Long.MAX_VALUE - duration) return@mapNotNull null
        val text = event["segs"]?.jsonArray?.joinToString("") {
            it.jsonObject["utf8"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        Caption(start, start + duration, text)
    }.sortedBy { it.startMs }.distinctBy { it.startMs }
}
