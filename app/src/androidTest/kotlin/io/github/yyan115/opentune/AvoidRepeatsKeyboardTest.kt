package io.github.yyan115.opentune

import android.util.Log
import android.view.Choreographer
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    private val compose = createAndroidComposeRule<MainActivity>()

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

    /**
     * Opens the page with a custom time and takes the days out, so that the line of the error
     * shows. The screen is at rest after that.
     *
     * Only the field with the cursor changes. A test that puts a text into another field moves the
     * cursor without a touch. The keyboard of Android 12 and 12L closes itself then now and then,
     * and nothing asks for it again.
     */
    private fun showTheLineOfTheError() {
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
        compose.scrollUntilThere("repeats-list", hasTestTag("repeats-days"))
        openTheKeyboard()
        compose.onNodeWithTag("repeats-days").performTextReplacement("")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(ERROR).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    /**
     * Taps the field of the days. The keyboard of Android 12L can keep the height of the screen
     * from before the test, and Android then shows nothing of it. It is built anew in that case.
     */
    private fun openTheKeyboard() {
        val days = compose.onNodeWithTag("repeats-days")
        days.performClick()
        try {
            compose.waitUntil(10_000) { keyboardTop() != null }
        } catch (_: ComposeTimeoutException) {
            Log.w("AvoidRepeatsKeyboardTest", "The keyboard did not come and is built anew")
            SoftKeyboard.renew()
            days.performClick()
        }
        val _ = settledKeyboardTop()
    }

    private fun assertTheKeyboardCoversNothing() {
        val top = settledKeyboardTop()
        val shown = fields.map { compose.onNodeWithTag(it) } +
            compose.onNodeWithText(ERROR)
        shown.forEach { node ->
            node.assertIsDisplayed()
            val place = node.fetchSemanticsNode()
            // The bounds of a node end where the list ends, so they do not tell that a part of it
            // is behind the keyboard.
            val end = place.positionInWindow.y + place.size.height
            assertTrue("The keyboard starts at $top and covers what ends at $end", end <= top)
        }
    }

    // Fixes: Keyboard covering the custom time of Avoid repeats on a small screen
    @Test fun theKeyboardCoversNeitherTheFieldsOfACustomTimeNorTheLineOfTheError() {
        showTheLineOfTheError()
        assertTheKeyboardCoversNothing()
    }

    /** Waits until the app has drawn two more frames, with the layout of what changed before. */
    private fun awaitTwoFrames() {
        val drawn = CountDownLatch(2)
        compose.runOnUiThread {
            val frames = Choreographer.getInstance()
            fun next() {
                frames.postFrameCallback {
                    drawn.countDown()
                    if (drawn.count > 0) next()
                }
            }
            next()
        }
        assertTrue("The app draws no frames", drawn.await(10, TimeUnit.SECONDS))
    }

    /** Whether Android holds the keyboard for shown. */
    private fun androidShowsIt() =
        "mInputShown=true" in ScreenOverride.shell("dumpsys input_method")

    /**
     * Opens or closes the keyboard and waits until the page is laid out for it. The wait does not
     * ask the rule of the screen, which would let the page look at the keyboard.
     *
     * The app knows at once that the keyboard goes, and tells Android when it has slid away. A
     * keyboard that is asked for in between goes with the one before.
     */
    private fun keyboard(open: Boolean) {
        compose.runOnUiThread {
            val window = compose.activity.window
            val keyboard = WindowCompat.getInsetsController(window, window.decorView)
            val type = WindowInsetsCompat.Type.ime()
            if (open) keyboard.show(type) else keyboard.hide(type)
        }
        val end = System.currentTimeMillis() + 20_000
        while ((keyboardTop() != null) != open || (!open && androidShowsIt())) {
            check(System.currentTimeMillis() < end) { "The keyboard did not move" }
            Thread.sleep(50)
        }
        awaitTwoFrames()
    }

    @Test fun theLineOfTheErrorIsAboveAKeyboardThatWentAndCameBackBeforeThePageLooked() {
        showTheLineOfTheError()
        assertTheKeyboardCoversNothing()
        keyboard(open = false)
        keyboard(open = true)
        compose.waitForIdle()
        assertTheKeyboardCoversNothing()
    }

    private companion object {
        /** What the page says about a time of no days, 0 hours and 0 minutes. */
        const val ERROR = "Time must be at least 1 minute"
    }
}
