package io.github.yyan115.opentune

import kotlin.math.abs
import kotlin.math.pow

/**
 * What the pixels of a text say about its colours. Every pixel of every text is looked at, and the
 * picture of a large phone has 4.5 million of them, so nothing here makes an object or works out a
 * power for a pixel.
 */
internal object PixelColours {
    /** The light that each of the 256 values of a channel gives. */
    private val lights = DoubleArray(256) {
        val c = it / 255.0
        if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    /** The light of [color], as the rule for the contrast of a text takes it. */
    fun light(color: Int): Double = 0.2126 * lights[(color shr 16) and 0xFF] +
        0.7152 * lights[(color shr 8) and 0xFF] + 0.0722 * lights[color and 0xFF]

    /**
     * The first of the [pixels] that has the colour of most of them. Colours that share the upper
     * half of each channel count as one.
     */
    fun mostCommon(pixels: IntArray): Int {
        fun group(color: Int) = ((color shr 12) and 0xF00) or ((color shr 8) and 0xF0) or
            ((color shr 4) and 0xF)
        val counts = IntArray(4096)
        for (pixel in pixels) counts[group(pixel)]++
        val most = counts.indices.maxBy { counts[it] }
        return pixels.first { group(it) == most }
    }

    /** The first of the [pixels] whose light is farthest from the one of [background]. */
    fun farthestFrom(background: Int, pixels: IntArray): Int {
        val behind = light(background)
        var farthest = background
        var most = 0.0
        for (pixel in pixels) {
            val gap = abs(light(pixel) - behind)
            if (gap > most) {
                most = gap
                farthest = pixel
            }
        }
        return farthest
    }
}
