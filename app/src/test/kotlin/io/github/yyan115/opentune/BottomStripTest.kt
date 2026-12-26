package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The reading of the strip behind the three buttons, on pictures with and without a band. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BottomStripTest {
    private val page = Color.rgb(0x10, 0x14, 0x18)
    private val height = 48

    /** A screen of 320 by 640 with a strip in the colour [strip] and three white buttons on it. */
    private fun screen(strip: Int): Bitmap =
        Bitmap.createBitmap(320, 640, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(page)
            // The bar at the top has a colour of its own, which says nothing about the strip.
            for (y in 0 until 24) for (x in 0 until 320) bitmap.setPixel(x, y, Color.RED)
            for (y in 640 - height until 640) for (x in 0 until 320) bitmap.setPixel(x, y, strip)
            for (button in listOf(60, 160, 260)) {
                for (y in 608 until 624) {
                    for (x in button - 8 until button + 8) bitmap.setPixel(x, y, Color.WHITE)
                }
            }
        }

    @Test fun aStripInTheColourOfTheScreenIsNoBand() =
        assertNull(BottomStrip.problem(screen(page), height))

    /** The small player on a wide screen, 5 dp above the strip and 16 dp from both sides. */
    private fun withACard(screen: Bitmap): Bitmap = screen.also { bitmap ->
        for (y in 540 until 640 - height - 5) {
            for (x in 16 until 304) bitmap.setPixel(x, y, Color.rgb(0x28, 0x2C, 0x34))
        }
    }

    @Test fun aCardThatFloatsAboveTheStripIsNoBand() =
        assertNull(BottomStrip.problem(withACard(screen(page)), height))

    @Test fun aBandBelowACardIsFound() {
        val found = BottomStrip.problem(withACard(screen(Color.rgb(0x28, 0x2C, 0x34))), height)
        assertEquals(
            "the strip behind the buttons is #282C34 and the screen above it is #101418",
            found
        )
    }

    /** The large screens of the nightly run have a smallest width of 701 and 800 dp. */
    @Test fun theTaskbarCoversTheStripOfALargeScreenFromAndroid12LOn() {
        val covered = (29..37).associateWith { version ->
            listOf(320, 411, 599, 600, 701, 800)
                .filter { BottomStrip.coveredBy(version, it) != null }
        }
        val large = listOf(600, 701, 800)
        assertEquals((29..37).associateWith { if (it < 32) emptyList() else large }, covered)
        assertEquals(
            "On Android 33 the taskbar covers the strip on a screen of 701 dp",
            BottomStrip.coveredBy(33, 701)
        )
    }

    @Test fun aStripInAnotherColourIsABand() {
        val found = BottomStrip.problem(screen(Color.rgb(0x40, 0x40, 0x40)), height)
        assertEquals(
            "the strip behind the buttons is #404040 and the screen above it is #101418",
            found
        )
    }

    @Test fun aVeilOverTheStripIsABand() {
        // Android draws a light veil over the strip where the app lets it.
        val found = BottomStrip.problem(screen(Color.rgb(0xE7, 0xE7, 0xE8)), height)
        assertTrue("A veil is found: $found", found.orEmpty().startsWith("the strip behind"))
    }
}
