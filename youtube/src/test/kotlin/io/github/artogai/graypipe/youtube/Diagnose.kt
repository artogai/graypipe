package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource

fun main(args: Array<String>) = runBlocking {
    val id = YouTubeLink.parse(args[0])?.video ?: args[0].takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        ?.let(::VideoId) ?: error("Set -Pvideo to a public video URL or ID")
    val seconds = args[2].ifEmpty { "120" }.toIntOrNull()
    require(seconds != null && seconds in 1..600) { "Use -Pseconds=1..600" }
    val profiles = YouTubeExtractor.playbackProfiles
    val requested = args[1].ifBlank { "auto" }
    val selected = if (requested in listOf("auto", "all")) profiles else profiles.filter { it.value == requested }
    require(selected.isNotEmpty()) { "Choose auto, all or ${profiles.map { it.value }}" }
    val extractor = YouTubeExtractor()
    var successes = 0
    try {
        for (profile in selected) {
            val start = TimeSource.Monotonic.markNow()
            val result = extractor.extract(id, profile, 1080)
            println("${profile.value} extraction=${result as? Extraction.Failure ?: "OK"} ms=${start.elapsedNow().inWholeMilliseconds}")
            when (result) {
                is Extraction.Failure -> if (!result.tryNextProfile()) break
                is Extraction.Source -> {
                    val status = if (result is Extraction.Segmented) checkSegments(result, seconds) else decode(result, seconds)
                    if (status == 0) {
                        successes++
                        if (requested == "auto") break
                    }
                    if (status !in 0..1) break
                }
            }
        }
    } finally {
        extractor.close()
    }
    check(successes == (if (requested == "all") selected.size else 1)) { "Playback check failed" }
}

private fun decode(source: Extraction.Source, seconds: Int): Int {
    val payload = buildJsonObject {
        put("seconds", seconds)
        put("agent", source.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value.orEmpty())
        when (source) {
            is Extraction.Direct -> {
                put("video", source.videoUrl)
                put("audio", source.audioUrl)
            }
            is Extraction.Segmented -> error("Use segment check")
            is Extraction.Combined -> put("combined", source.url)
            is Extraction.Hls -> {
                put("manifest", source.manifestUrl)
                put("live", source.live)
            }
        }
    }
    // Signed URLs go through an anonymous pipe, never process arguments or reports.
    val process = ProcessBuilder("python3", "-I", "diagnostics/decode.py")
        .redirectOutput(ProcessBuilder.Redirect.INHERIT)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    try {
        process.outputStream.bufferedWriter().use { it.write(payload.toString()) }
        check(process.waitFor(seconds + 90L, TimeUnit.SECONDS)) { "Decoder timeout" }
        return process.exitValue()
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}
