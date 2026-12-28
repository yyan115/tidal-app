package io.github.yyan115.opentune

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yyan115.opentune.ui.rememberKeptScreens
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a screen remembers stays while it is on the stack, and goes when it leaves the stack. */
@RunWith(RobolectricTestRunner::class)
class KeptScreensTest {
    @get:Rule val compose = createComposeRule()
    private val restoration by lazy { StateRestorationTester(compose) }
    private var top by mutableStateOf("library")
    private var onStack by mutableStateOf(setOf("library", "settings"))

    private fun open() = restoration.setContent {
        rememberKeptScreens(onStack).Show(top) {
            var text by rememberSaveable { mutableStateOf("nothing") }
            Column {
                Text("$top $text")
                TextButton(onClick = { text = "typed" }) { Text("Type") }
            }
        }
    }

    private fun show(screen: String) {
        top = screen
        compose.waitForIdle()
    }

    private fun leaveTheStack() {
        onStack = setOf("settings")
        compose.waitForIdle()
        onStack = setOf("library", "settings")
        compose.waitForIdle()
    }

    /** The library is typed in, then Settings open over it, and the activity is built again. */
    private fun buildTheActivityAgainBehindSettings(times: Int) {
        open()
        compose.onNodeWithText("Type").performClick()
        compose.onNodeWithText("library typed").assertIsDisplayed()
        show("settings")
        repeat(times) { restoration.emulateSavedInstanceStateRestore() }
    }

    // Fixes: Library folder of the previous TIDAL account open after a change of theme or text size
    @Test fun aScreenThatLeavesTheStackIsForgottenAfterTheActivityWasBuiltAgain() {
        buildTheActivityAgainBehindSettings(times = 2)
        leaveTheStack()
        show("library")
        compose.onNodeWithText("library nothing").assertIsDisplayed()
    }

    @Test fun aScreenThatStaysOnTheStackKeepsWhatItRemembersOverThat() {
        buildTheActivityAgainBehindSettings(times = 2)
        show("library")
        compose.onNodeWithText("library typed").assertIsDisplayed()
    }

    @Test fun aScreenThatLeavesTheStackIsForgottenAtOnce() {
        buildTheActivityAgainBehindSettings(times = 0)
        leaveTheStack()
        show("library")
        compose.onNodeWithText("library nothing").assertIsDisplayed()
    }
}
