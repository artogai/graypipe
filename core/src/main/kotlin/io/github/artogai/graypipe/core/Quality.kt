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

/** The height of a 9:16 video that is as good as [limit]. */
internal fun uprightHeight(limit: Int) = (limit * 16L / 9).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

/**
 * The extractor limits the height, which is the long side of a vertical video. Finds the height that [limit]
 * really allows, if this one is too low, or too high because a Short turned out to have another shape.
 */
internal fun Extraction.Source.betterWithin(limit: Int): Int? {
    val (width, height, heights) = when (this) {
        is Extraction.Direct -> Triple(width, height, availableHeights)
        is Extraction.Segmented -> Triple(width, height, availableHeights)
        else -> return null
    }
    if (width == null) return null
    if (width >= height) return if (height <= limit) null else heights.filter { it <= limit }.maxOrNull()
    val fits = qualityStep(height) <= limit
    return heights.filter { (!fits || it > height) && qualityStep(it) <= limit }.maxOrNull()
}
