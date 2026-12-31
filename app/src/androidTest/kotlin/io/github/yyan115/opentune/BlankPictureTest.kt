package io.github.yyan115.opentune

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.AssumptionViolatedException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The check of the texts tells a black picture of the screen from a text that is hard to read. */
@RunWith(AndroidJUnit4::class)
class BlankPictureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aBlackPictureIsNamedWithTheStateOfTheScreen() {
        // Without the bars of the system, a black page with a black text is black to the edges.
        compose.runOnUiThread {
            val window = compose.activity.window
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
                Text("Black on black", color = Color.Black)
            }
        }
        val problems = Readability.problems(compose)
        assertEquals("The state of the screen and the text: $problems", 2, problems.size)
        val state = problems.first().lines()
        assertEquals("the whole picture is #000000, with the bars of the system", state[0])
        assertTrue(state[1], "ComponentActivity" in state[1])
        assertTrue(state[2], "Awake" in state[2])
    }

    @Test fun aDisplayThatShowsBlackInThePlaceOfTheAppIsNamedByTheFirstTestOnly() {
        compose.setContent { Box(Modifier.fillMaxSize().background(Color.Red)) }
        compose.waitForIdle()
        val test = DisplayPicture.test
        try {
            // The display that an emulator showed: the bars of the system and black between them.
            DisplayPicture.camera = { DisplayPicture.asItIs()?.let(::blackenedBetweenTheBars) }
            DisplayPicture.patienceMillis = 1_000
            DisplayPicture.test = "the first test"
            val named = assertThrows(DisplayHidesTheApp::class.java) {
                val _ = DisplayPicture.ofTheApp()
            }
            assertTrue(named.message, "shows black where the app is" in named.message.orEmpty())
            DisplayPicture.test = "a later test"
            val leftOut = assertThrows(AssumptionViolatedException::class.java) {
                val _ = DisplayPicture.ofTheApp()
            }
            assertTrue(leftOut.message, "since the first test" in leftOut.message.orEmpty())
            // A display that shows the app again is read as before, and the next fault is new.
            DisplayPicture.camera = DisplayPicture::asItIs
            DisplayPicture.ofTheApp().recycle()
            DisplayPicture.camera = { DisplayPicture.asItIs()?.let(::blackenedBetweenTheBars) }
            val again = assertThrows(DisplayHidesTheApp::class.java) {
                val _ = DisplayPicture.ofTheApp()
            }
            assertTrue(again.message, "black" in again.message.orEmpty())
        } finally {
            DisplayPicture.camera = DisplayPicture::asItIs
            DisplayPicture.patienceMillis = DisplayPicture.PATIENCE_MILLIS
            DisplayPicture.test = test
            // The picture that is read forgets the fault, so that no later test is left out.
            DisplayPicture.ofTheApp().recycle()
        }
    }

    private fun blackenedBetweenTheBars(picture: Bitmap): Bitmap {
        val changed = picture.copy(Bitmap.Config.ARGB_8888, true)
        picture.recycle()
        val system = Resources.getSystem()
        fun height(name: String) =
            system.getDimensionPixelSize(system.getIdentifier(name, "dimen", "android"))
        val paint = Paint().apply { color = android.graphics.Color.BLACK }
        Canvas(changed).drawRect(
            0f,
            height("status_bar_height").toFloat(),
            changed.width.toFloat(),
            (changed.height - height("navigation_bar_height")).toFloat(),
            paint
        )
        return changed
    }
}
