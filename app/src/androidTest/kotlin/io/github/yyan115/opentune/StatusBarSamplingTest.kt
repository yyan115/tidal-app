package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The colour check on the picture that an Android 12L emulator of the nightly run gave: the active
 * button "30 days" of the statistics page, with dark text on light blue, in a dark theme. The first
 * rows of the page lie under the status bar, and its white icons hang down onto the button.
 */
@RunWith(AndroidJUnit4::class)
class StatusBarSamplingTest {
    private val page = Color.rgb(0x0F, 0x10, 0x12)
    private val blue = Color.rgb(0x8A, 0xB4, 0xFF)
    private val navy = Color.rgb(0x0A, 0x1A, 0x3A)

    /**
     * The button at 251..410 by 36..232, its text below the status bar, and the icons of the status
     * bar down to row 48.
     */
    private fun picture(): Bitmap =
        Bitmap.createBitmap(1080, 400, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(page)
            for (x in 251 until 410) for (y in 36 until 232) bitmap.setPixel(x, y, blue)
            for (x in 315 until 390) for (y in 14 until 48) bitmap.setPixel(x, y, Color.WHITE)
            for (x in 290 until 370) for (y in 80 until 100) bitmap.setPixel(x, y, navy)
        }

    private val button = Rect(251f, 36f, 410f, 232f)

    @Test fun theIconsOfTheStatusBarAreNotTheColourOfTheText() {
        val bitmap = picture()
        // The way that the check looked before: the whole box, in which the icons are the colour
        // that is farthest from the blue.
        val before = Readability.coloursIn(bitmap, button, statusBar = 0)!!
        assertEquals(
            "The icons were taken for the text",
            Color.WHITE,
            before.first or 0xFF000000.toInt()
        )
        assertTrue(
            "That is the failure of the nightly run",
            Readability.contrast(before.first, before.second) < 2.5
        )
        // Below the status bar, which is 63 pixels at this density, only the text is left.
        val now = Readability.coloursIn(bitmap, button, statusBar = 63)!!
        assertEquals(navy, now.first or 0xFF000000.toInt())
        assertEquals(blue, now.second or 0xFF000000.toInt())
        assertTrue(Readability.contrast(now.first, now.second) > 5.0)
        bitmap.recycle()
    }

    /**
     * The picture of a screen with the three buttons of the navigation: a bar of 126 pixels at the
     * bottom in light grey, over the lower rows of the app, which hold a text of the same near
     * white as the app.
     */
    private fun pictureWithNavigationBar(): Bitmap =
        Bitmap.createBitmap(1080, 400, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(Color.rgb(0xF6, 0xF9, 0xFA))
            for (x in 0 until 1080) {
                for (y in 274 until 400) {
                    bitmap.setPixel(x, y, Color.rgb(0xC9, 0xCC, 0xCE))
                }
            }
            for (x in 20 until 60) for (y in 300 until 310) bitmap.setPixel(x, y, Color.WHITE)
        }

    @Test fun aTextUnderTheNavigationBarIsNotJudgedByTheColourOfTheBar() {
        val bitmap = pictureWithNavigationBar()
        val cell = Rect(0f, 290f, 90f, 350f)
        val before = Readability.coloursIn(bitmap, cell, statusBar = 0)!!
        assertTrue(
            "Without the bar the cell has the contrast of the bar and the text",
            Readability.contrast(before.first, before.second) < 2.5
        )
        assertEquals(
            null,
            Readability.coloursIn(bitmap, cell, statusBar = 0, navigationBar = 126)
        )
        bitmap.recycle()
    }

    @Test fun aTextAboveTheNavigationBarIsStillLookedAt() {
        val bitmap = pictureWithNavigationBar()
        val cell = Rect(0f, 200f, 90f, 260f)
        assertTrue(
            Readability.coloursIn(bitmap, cell, statusBar = 0, navigationBar = 126) != null
        )
        // A text that reaches over the edge of the bar is looked at only above the bar, where some
        // of its letters show.
        for (x in 20 until 60) {
            for (y in 240 until 250) bitmap.setPixel(x, y, Color.rgb(0x80, 0x80, 0x80))
        }
        val over = Readability.coloursIn(
            bitmap,
            Rect(0f, 214f, 90f, 284f),
            statusBar = 0,
            navigationBar = 126
        )
        assertTrue("The part above the bar is looked at", over != null)
        assertEquals(
            "The bar is not in it",
            Color.rgb(0xF6, 0xF9, 0xFA),
            over!!.second or 0xFF000000.toInt()
        )
        bitmap.recycle()
    }

    @Test fun aTextThatLiesMostlyUnderTheStatusBarIsLeftAlone() {
        val bitmap = picture()
        assertEquals(
            null,
            Readability.coloursIn(bitmap, Rect(251f, 0f, 410f, 100f), statusBar = 63)
        )
        bitmap.recycle()
    }
}
