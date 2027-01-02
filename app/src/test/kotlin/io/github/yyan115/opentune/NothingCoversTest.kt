package io.github.yyan115.opentune

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** On a small phone the keyboard does not lie over what the listener waits for. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xhdpi")
class NothingCoversTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun keyboard(height: Int) {
        val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        compose.runOnUiThread {
            val _ = ViewCompat.dispatchApplyWindowInsets(content.getChildAt(0), insets)
        }
        compose.waitForIdle()
    }

    @Test fun theSignThatASearchRunsStandsAboveTheKeyboard() {
        val answer = CountDownLatch(1)
        stage.before = { if ("search" in it) answer.await(20, TimeUnit.SECONDS) }
        stage.show()
        compose.onNodeWithText(stage.text(R.string.nav_search)).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("song")
        val window = compose.activity.window.decorView.height
        val height = (KEYBOARD * compose.activity.resources.displayMetrics.density).toInt()
        keyboard(height)
        val sign = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
        stage.until("the sign") { compose.onAllNodes(sign).fetchSemanticsNodes().isNotEmpty() }
        val end = compose.onNode(sign).fetchSemanticsNode().boundsInWindow.bottom
        answer.countDown()
        assertTrue("It ends at $end of $window, keyboard $height", end <= window - height)
    }

    private companion object {
        /** The height of a keyboard with its row of suggestions. */
        const val KEYBOARD = 290
    }
}
