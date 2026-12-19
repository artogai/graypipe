package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import java.io.DataOutputStream
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal suspend fun checkSegments(source: Extraction.Segmented, seconds: Int): Int = try {
    withTimeout(seconds * 1000L + 90_000) {
        val start = TimeSource.Monotonic.markNow()
        val target = minOf(seconds * 1000L, source.durationMs - 500)
        println("SABR ${source.height}p durationMs=${source.durationMs}")
        listOf("video" to source.video, "audio" to source.audio).map { (name, track) ->
            async(Dispatchers.IO) {
                val decoder = ProcessBuilder("python3", "-I", "diagnostics/segments.py", name)
                    .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
                try {
                    DataOutputStream(decoder.outputStream.buffered()).use { output ->
                        fun send(segment: MediaSegment) {
                            output.writeInt(if (segment.initialization) -segment.bytes.size else segment.bytes.size)
                            output.write(segment.bytes)
                            output.flush()
                        }
                        var end = 0L
                        track.segments(0) { start.elapsedNow().inWholeMilliseconds }.first { chunk ->
                            send(chunk)
                            if (chunk.initialization) return@first false
                            check(chunk.startMs!! <= end + 500)
                            end = chunk.startMs!! + chunk.durationMs!!
                            delay(minOf(end, target) - start.elapsedNow().inWholeMilliseconds)
                            end >= target
                        }
                        println("$name delivered through ${end}ms")
                        for (seek in listOf(source.durationMs / 2, (source.durationMs - 12_000).coerceAtLeast(0), 0L)) {
                            val chunk = track.segments(seek) { seek }.first {
                                send(it)
                                !it.initialization
                            }
                            val time = chunk.startMs!!
                            println("$name seek=${seek}ms segment=${time}ms")
                            check(time <= seek + 500 && time + chunk.durationMs!! >= seek - 500)
                        }
                    }
                    check(decoder.waitFor(10, TimeUnit.SECONDS) && decoder.exitValue() == 0)
                } finally {
                    if (decoder.isAlive) decoder.destroyForcibly()
                }
            }
        }.awaitAll()
    }
    println("PASS")
    0
} catch (e: SegmentFailure) {
    println("SABR failed ${e.problem}")
    when (e.problem) {
        PlaybackProblem.RATE_LIMIT -> 29
        PlaybackProblem.ATTESTATION -> 2
        else -> 1
    }
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    println("SABR failed ${e.javaClass.simpleName}")
    1
}
