package io.github.artogai.graypipe.core

import kotlin.math.abs
import kotlin.math.roundToInt

private val steps = listOf(144, 240, 360, 480, 720, 1080, 1440, 2160, 4320)

/**
 * The number in YouTube's name of a quality. 1920×1078, 1920×804 and 1080×1920 are all 1080p there:
 * it is the height of a 16:9 frame that holds the picture, turned for vertical videos.
 */
fun qualityStep(width: Int, height: Int): Int {
    val frame = maxOf(minOf(width, height), (maxOf(width, height) * 9 / 16f).roundToInt())
    return steps.minBy { abs(it - frame) }.takeIf { abs(it - frame) <= it / 20 } ?: frame
}

/** [qualityStep] of another height of the same video. */
fun Extraction.Source.qualityStep(other: Int): Int {
    val (width, height) = when (this) {
        is Extraction.Direct -> width to height
        is Extraction.Segmented -> width to height
        else -> null to 0
    }
    return if (width == null) other else qualityStep((width.toFloat() * other / height).roundToInt(), other)
}

/** The long side of a 16:9 frame of quality [limit]. */
fun longSide(limit: Int) = (limit * 16L / 9).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

/** Null while the shape is unknown, as on HLS. */
internal val Extraction.Source.upright: Boolean?
    get() = when (this) {
        is Extraction.Direct -> width?.let { it < height }
        is Extraction.Segmented -> width?.let { it < height }
        else -> null
    }

/**
 * The extractor limits the height. That is the long side of a vertical video, and a widescreen video is lower than
 * its quality says. Finds the height that [limit] really allows, if this one is too low or too high.
 */
internal fun Extraction.Source.betterWithin(limit: Int): Int? {
    val upright = upright ?: return null
    val (height, heights) = when (this) {
        is Extraction.Direct -> height to availableHeights
        is Extraction.Segmented -> height to availableHeights
        else -> return null
    }
    val fits = qualityStep(height) <= limit
    // A horizontal video that fits is already the best one.
    if (fits && !upright) return null
    return heights.filter { (!fits || it > height) && qualityStep(it) <= limit }.maxOrNull()
}
