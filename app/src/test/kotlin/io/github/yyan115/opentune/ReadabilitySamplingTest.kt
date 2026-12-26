package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A bar of the system can cut the box of a text so that the letters lie in the part under the bar.
 * What is left of the box shows one colour, which says nothing about the text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadabilitySamplingTest {
    private val paper = Color.rgb(0x06, 0x13, 0x1C)

    // A line of text of 16 pixels near the bottom of a screen of 320 by 640.
    private val cell = Rect(0f, 608f, 26f, 624f)

    /** The screen with the letters of the line in the lower half of its box. */
    private fun picture(letters: Int): Bitmap =
        Bitmap.createBitmap(320, 640, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(paper)
            for (x in 4 until 22) {
                for (y in 618 until 622) bitmap.setPixel(x, y, letters)
            }
        }

    @Test fun aTextWhoseLettersLieUnderTheBarIsNotJudgedByTheRestOfItsBox() {
        val bitmap = picture(Color.WHITE)
        // The bar takes the last 24 rows. The upper half of the box is left, without a letter.
        assertEquals(null, Readability.coloursIn(bitmap, cell, statusBar = 0, navigationBar = 24))
        bitmap.recycle()
    }

    @Test fun theSameTextIsJudgedWhenNoBarCutsIt() {
        val bitmap = picture(Color.WHITE)
        val colours = Readability.coloursIn(bitmap, cell, statusBar = 0)
        assertNotNull(colours)
        assertTrue(Readability.contrast(colours!!.first, colours.second) > 10.0)
        bitmap.recycle()
    }

    @Test fun aTextInTheColourOfItsBackgroundIsStillFoundWhenNoBarCutsIt() {
        val bitmap = picture(paper)
        val colours = Readability.coloursIn(bitmap, cell, statusBar = 0)
        assertNotNull(colours)
        assertEquals(1.0, Readability.contrast(colours!!.first, colours.second), 0.01)
        bitmap.recycle()
    }

    /** The colours as the rule describes them, worked out for each pixel by itself. */
    private fun coloursByTheRule(pixels: List<Int>): Pair<Int, Int> {
        fun light(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        fun luminance(color: Int) = 0.2126 * light(Color.red(color)) +
            0.7152 * light(Color.green(color)) + 0.0722 * light(Color.blue(color))
        val groups = pixels.groupBy { it and 0xF0F0F0 }
        val background = groups.values.maxBy { it.size }.first()
        return pixels.maxBy { abs(luminance(it) - luminance(background)) } to background
    }

    @Test fun theColoursAreThoseOfTheRuleInAnyPicture() {
        val random = Random(20)
        repeat(200) { round ->
            val back = random.nextInt() or Color.BLACK
            val letters = random.nextInt() or Color.BLACK
            val pixels = List(26 * 16) {
                when (random.nextInt(10)) {
                    in 0..5 -> back
                    in 6..7 -> letters
                    else -> random.nextInt() or Color.BLACK
                }
            }
            val bitmap = Bitmap.createBitmap(26, 16, Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels.toIntArray(), 0, 26, 0, 0, 26, 16)
            assertEquals(
                "Picture $round",
                coloursByTheRule(pixels),
                Readability.coloursIn(bitmap, Rect(0f, 0f, 26f, 16f), statusBar = 0)
            )
            bitmap.recycle()
        }
    }

    @Test fun aPictureOfOneColourIsToldApartFromAPictureWithALineOfText() {
        val blank = Bitmap.createBitmap(320, 640, Bitmap.Config.ARGB_8888)
        blank.eraseColor(Color.BLACK)
        assertEquals(Color.BLACK, BlankPicture.colourOf(blank))
        // The clock in the bar of the system is enough to tell that the screen is shown.
        for (x in 20 until 60) for (y in 8 until 18) blank.setPixel(x, y, Color.WHITE)
        assertEquals(null, BlankPicture.colourOf(blank))
        blank.recycle()
    }

    @Test fun aCutTextThatShowsLettersAboveTheBarIsStillJudged() {
        val bitmap = picture(Color.WHITE)
        for (x in 4 until 22) {
            for (y in 610 until 613) bitmap.setPixel(x, y, Color.rgb(0x10, 0x20, 0x2A))
        }
        val colours = Readability.coloursIn(bitmap, cell, statusBar = 0, navigationBar = 24)
        assertNotNull(colours)
        assertTrue(Readability.contrast(colours!!.first, colours.second) < 2.0)
        bitmap.recycle()
    }

    @Test fun aTextThatStaysHardToReadCountsAlsoWhenTheDimmingOverItEnds() {
        fun reading(text: String, contrast: String, colours: String, at: String = "(8.0, 9.0)") =
            "\"$text\" has contrast $contrast (text $colours) at Offset$at 91 x 16 shown Rect"
        val dimmed = listOf(
            reading("Hard to read", "1.1", "#0C0D0E on #060607"),
            reading("Easy to read", "2.0", "#414346 on #060607"),
            reading("Moved", "1.1", "#0C0D0E on #060607")
        )
        val later = listOf(
            reading("Hard to read", "1.3", "#2A2C30 on #0F1012"),
            reading("Moved", "1.3", "#2A2C30 on #0F1012", at = "(8.0, 40.0)")
        )
        assertEquals(later.take(1), stillHardToRead(dimmed, later))
    }
}
