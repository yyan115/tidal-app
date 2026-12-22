package io.github.yyan115.opentune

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
import org.junit.Assert.assertTrue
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
}
