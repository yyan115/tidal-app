package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry

/**
 * The strip of the screen behind the three buttons of the system. It has the colour of the screen
 * above it and no band of another colour, whatever the screen is. A band shows where the system
 * draws a veil over the strip, or where a window does not reach the bottom edge.
 */
object BottomStrip {
    @IgnorableReturnValue
    fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)
        return java.io.FileInputStream(descriptor.fileDescriptor).bufferedReader().use {
            it.readText()
        }
    }

    /**
     * The reason why the strip says nothing about the app on a phone with this [version] of Android
     * and this smallest width, or null when it shows the app. It is known before the phone has the
     * three buttons.
     *
     * On a large screen Android 12L and later have the taskbar of the launcher there. It covers the
     * app with a colour of its own, which is light by day and dark at night, and no app can change
     * it. A phone with the three buttons shows the app behind them on every version.
     */
    fun coveredBy(version: Int, smallestWidthDp: Int): String? =
        "On Android $version the taskbar covers the strip on a screen of $smallestWidthDp dp"
            .takeIf {
                version >= Build.VERSION_CODES.S_V2 && smallestWidthDp >= LARGE_SCREEN_DP
            }

    /** The smallest width from which Android has a taskbar that stays. */
    private const val LARGE_SCREEN_DP = 600

    /**
     * The colour that most pixels of the rows from [from] to [to] have. The icons of the buttons
     * are few, so they do not decide. Colours that share the upper six bits of each channel count
     * as one, and the result is their average.
     */
    fun dominant(bitmap: Bitmap, from: Int, to: Int): Int {
        val width = bitmap.width
        val pixels = IntArray(width * (to - from))
        bitmap.getPixels(pixels, 0, width, 0, from, width, to - from)
        fun group(color: Int) = (Color.red(color) shr 2 shl 12) or
            (Color.green(color) shr 2 shl 6) or (Color.blue(color) shr 2)
        val counts = IntArray(1 shl 18)
        for (pixel in pixels) counts[group(pixel)]++
        val most = counts.indices.maxBy { counts[it] }
        val same = pixels.filter { group(it) == most }
        return Color.rgb(
            same.sumOf(Color::red) / same.size,
            same.sumOf(Color::green) / same.size,
            same.sumOf(Color::blue) / same.size
        )
    }

    /**
     * A description of the band, or null when the strip has the colour of the screen above it.
     *
     * Only the rows next to the strip count. The strip is 48 dp high, and a twelfth of it are 4 dp.
     * The small player is a card that floats 5 dp above the strip on a wide screen, and what lies
     * between them is the page.
     */
    fun problem(bitmap: Bitmap, navigationHeight: Int, tolerance: Int = 10): String? {
        if (navigationHeight <= 0 || navigationHeight >= bitmap.height / 4) return null
        val top = bitmap.height - navigationHeight
        val strip = dominant(bitmap, top, bitmap.height)
        val above = dominant(bitmap, top - 2 - maxOf(navigationHeight / 12, 4), top - 2)
        val gap = maxOf(
            Math.abs(Color.red(strip) - Color.red(above)),
            Math.abs(Color.green(strip) - Color.green(above)),
            Math.abs(Color.blue(strip) - Color.blue(above))
        )
        return if (gap > tolerance) {
            "the strip behind the buttons is #%06X and the screen above it is #%06X".format(
                strip and 0xFFFFFF,
                above and 0xFFFFFF
            )
        } else {
            null
        }
    }
}
