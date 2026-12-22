package io.github.yyan115.opentune

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The check of the texts passes over a message of Android that lies on the screen, which hid a text
 * in a run of the night and failed a sound screen.
 */
@RunWith(AndroidJUnit4::class)
class ReadabilityToastTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aTextUnderAToastIsLookedAtWhenTheToastIsGone() {
        compose.setContent {
            OpenTuneTheme("ocean") {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    // Small texts over the whole screen, so that some of them lie under the toast
                    // wherever the version of Android puts it.
                    Column {
                        repeat(40) { row ->
                            Row(Modifier.weight(1f)) {
                                repeat(12) {
                                    Text("${row % 10}$it", Modifier.weight(1f), fontSize = 9.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals(emptyList<String>(), Readability.problems(compose))
        // A toast without a text is a plain box, so a text under it has no pixels of its own.
        instrumentation.runOnMainSync {
            Toast.makeText(instrumentation.targetContext, " ".repeat(60), Toast.LENGTH_LONG).show()
        }
        val end = System.currentTimeMillis() + 5_000
        while (!Readability.toastShows() && System.currentTimeMillis() < end) Thread.sleep(50)
        assertTrue("The toast shows", Readability.toastShows())
        assertEquals(emptyList<String>(), Readability.problems(compose))
    }
}
