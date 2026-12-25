package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Rect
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
