package io.github.yyan115.opentune

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.companion.DialogActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The dialog of another app that a test puts over the app and ends again. */
@RunWith(AndroidJUnit4::class)
class DialogActivityTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val testApp = instrumentation.context.packageName

    @Before fun showTheApp() = compose.setContent { Text("The app") }

    private fun awaitTheDialog(shown: Boolean) {
        val end = System.currentTimeMillis() + 20_000
        var top = top()
        while (("DialogActivity" in top) != shown) {
            assertTrue("On top is $top", System.currentTimeMillis() < end)
            Thread.sleep(50)
            top = top()
        }
    }

    private fun top() = ScreenOverride.shell("dumpsys activity activities").lineSequence()
        .firstOrNull { "ResumedActivity" in it }.orEmpty().trim()

    @Test fun aSecondStartGivesTheDialogThatShowsANewTime() {
        DialogActivity.over(context, testApp, 60_000) {
            awaitTheDialog(true)
            context.startActivity(DialogActivity.start(testApp, 100))
            awaitTheDialog(false)
        }
    }

    @Test fun theDialogGoesAlsoWhenWhatItLiesOverFails() {
        val failure = assertThrows(IllegalStateException::class.java) {
            DialogActivity.over(context, testApp, 60_000) {
                awaitTheDialog(true)
                error("planted")
            }
        }
        assertEquals("planted", failure.message)
        awaitTheDialog(false)
    }
}
