package io.github.artogai.graypipe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import kotlin.math.abs

/** Compare only the player, excluding changing status icons, keyboard and recommendations. */
internal fun checkPlayerScreenshot(frame: Rect, wide: Boolean) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val automation = instrumentation.uiAutomation
    automation.waitForIdle(250, 5_000)
    val screen = checkNotNull(automation.takeScreenshot())
    val context = instrumentation.targetContext
    val name = if (wide) "landscape.png" else "portrait.png"
    val shot = Bitmap.createBitmap(screen, frame.left, frame.top, frame.width(), frame.height())
    context.filesDir.resolve(name).outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }

    // Also check system chrome outside the player crop, including non-reference devices.
    if (wide) {
        for (x in (0 until frame.left) + (frame.right until screen.width)) {
            assertEquals("Cutout at x=$x", Color.BLACK, screen.getPixel(x, screen.height / 2))
        }
    } else {
        assertTrue("Bright navigation area", Color.luminance(screen.getPixel(5, screen.height - 5)) < .1f)
    }
    // The synthetic clip is teal. A stale surface crop after rotation leaves this area black.
    val contentWidth = minOf(shot.width, shot.height * 16 / 9)
    val edge = shot.getPixel(shot.width / 2 + contentWidth * 2 / 5, shot.height / 2)
    assertTrue("Missing video near right edge", Color.green(edge) > 95 && Color.red(edge) < 70)
    val metrics = context.resources.displayMetrics
    if (frame.left != 0 || frame.right != screen.width || Build.VERSION.SDK_INT != 35 || metrics.densityDpi != 220 || context.resources.configuration.fontScale != 1f ||
        minOf(screen.width, screen.height) != 540 || maxOf(screen.width, screen.height) != 1140) return
    val expected = instrumentation.context.assets.open(name).use { BitmapFactory.decodeStream(it) }
    assertEquals(expected.width, shot.width)
    assertEquals(expected.height, shot.height)
    fun changed(shift: Int): Int {
        var count = 0
        for (y in maxOf(0, -shift) until minOf(shot.height, shot.height - shift)) for (x in 0 until shot.width) {
            val a = expected.getPixel(x, y)
            val b = shot.getPixel(x, y + shift)
            if (abs(Color.red(a) - Color.red(b)) > 24 || abs(Color.green(a) - Color.green(b)) > 24 ||
                abs(Color.blue(a) - Color.blue(b)) > 24) count++
        }
        return count
    }
    // Rounding may place the whole player one pixel higher or lower.
    assertTrue("$name changed by ${changed(0)} pixels",
        listOf(0, 1, -1).any { changed(it) < shot.width * shot.height * .003 })
}
