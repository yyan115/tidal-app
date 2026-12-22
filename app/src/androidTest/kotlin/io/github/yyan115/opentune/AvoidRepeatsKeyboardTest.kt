package io.github.yyan115.opentune

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.ui.MainViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * On a small screen the keyboard takes the lower half of the page of Avoid repeats. The fields of a
 * custom time and the line of the error stay above it.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AvoidRepeatsKeyboardTest {
    // The keyboard goes for a moment when the next field takes the focus, and the page follows each
    // change of it. The default dispatcher of the rule tells the page of a change only when the
    // test waits for the screen, so the page can miss that moment and leave the line of the error
    // under the keyboard. This dispatcher tells the page at once, as the app does.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val compose = createAndroidComposeRule<MainActivity>(
        effectContext = UnconfinedTestDispatcher()
    )

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    // The screen of a small phone, 360 dp by 640 dp, on which the fields of a custom time stand at
    // the bottom of the page.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(
        SmallScreen("720x1280", "320")
    ).around(SoftKeyboard()).around(compose).around(ClosedKeyboard())
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val fields = listOf("repeats-days", "repeats-hours", "repeats-minutes")

    /**
     * Where the keyboard starts, in the window of the app, or null while no keyboard is on the
     * screen.
     */
    private fun keyboardTop(): Int? {
        var top: Int? = null
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            val insets = ViewCompat.getRootWindowInsets(view)
            if (insets?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
                top = view.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            }
        }
        return top
    }

    /**
     * Waits until the keyboard is on the screen and has stopped moving, and returns where it
     * starts.
     */
    private fun settledKeyboardTop(): Int {
        var last: Int? = null
        compose.waitUntil(20_000) {
            val now = keyboardTop()
            val settled = now != null && now == last
            last = now
            if (!settled) Thread.sleep(300)
            settled
        }
        return checkNotNull(last)
    }

    @After fun reset() {
        compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 0) } }
    }

    // Fixes: Keyboard covering the custom time of Avoid repeats on a small screen
    @Test fun theKeyboardCoversNeitherTheFieldsOfACustomTimeNorTheLineOfTheError() {
        // Two days is none of the preset windows, so the page opens with the fields of a custom
        // time.
        compose.runOnIdle {
            model.settings {
                it.copy(
                    theme = "dark",
                    welcomeDone = true,
                    offline = false,
                    avoidRepeatMinutes = 2 * 1440
                )
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Avoid repeats"))
        compose.onNode(hasText("Avoid repeats") and hasClickAction()).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("repeats-days").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("repeats-days").performClick()
        settledKeyboardTop()
        fields.forEach { compose.onNodeWithTag(it).performTextReplacement("") }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Time must not be empty").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        val top = settledKeyboardTop()
        val shown = fields.map { compose.onNodeWithTag(it) } +
            compose.onNodeWithText("Time must not be empty")
        shown.forEach { node ->
            node.assertIsDisplayed()
            val bounds = node.fetchSemanticsNode().boundsInWindow
            assertTrue(
                "The keyboard starts at $top and covers what ends at ${bounds.bottom}",
                bounds.bottom <= top
            )
        }
    }
}
