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

/** The extractor limits the height, which is the long side of a vertical video. Finds the height that [limit] really allows. */
internal fun Extraction.Source.tallerWithin(limit: Int): Int? {
    val (width, height, heights) = when (this) {
        is Extraction.Direct -> Triple(width, height, availableHeights)
        is Extraction.Segmented -> Triple(width, height, availableHeights)
        else -> return null
    }
    if (width == null || width >= height) return null
    return heights.filter { it > height && qualityStep(it) <= limit }.maxOrNull()
}
