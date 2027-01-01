package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Back reaches the window that is meant, which is not always the one that had the focus last. */
@RunWith(AndroidJUnit4::class)
class KeyToTheWindowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var dialog by mutableStateOf(true)
    private var backsOfThePage = 0

    private fun showADialog() = compose.setContent {
        BackHandler { backsOfThePage++ }
        Text("Page")
        if (dialog) {
            Dialog(onDismissRequest = { dialog = false }) {
                Text("Dialog", Modifier.testTag("dialog"))
            }
        }
    }

    private fun theDialogClosedAndThePageDidNot() {
        compose.waitUntil(10_000) { !dialog }
        compose.waitForIdle()
        assertEquals("Back presses of the page", 0, backsOfThePage)
    }

    @Test fun backFromATagClosesTheWindowThatHoldsIt() {
        showADialog()
        KeyToTheWindow.backFrom(compose, "dialog")
        theDialogClosedAndThePageDidNot()
    }

    @Test fun backFromTheTopWindowClosesTheDialogByEachWayToSendIt() {
        showADialog()
        for (back in Back.entries) {
            dialog = true
            compose.waitForIdle()
            val window = KeyToTheWindow.backFromTheTopWindow(back)
            theDialogClosedAndThePageDidNot()
            compose.waitUntil(10_000) { !window.isAttachedToWindow }
        }
    }

    // A pop-up that takes no keys is shown last, and it never gets the focus.
    private fun showAPopUpThatTakesNoKeys() = compose.setContent {
        BackHandler { backsOfThePage++ }
        Popup(properties = PopupProperties(focusable = false)) {
            Text("Pop-up", Modifier.testTag("popup"))
        }
    }

    @Test fun aWindowThatNeverGetsTheFocusIsNamed() {
        showAPopUpThatTakesNoKeys()
        val failure = assertThrows(AssertionError::class.java) {
            KeyToTheWindow.backFrom(compose, "popup", limitMillis = 1_000)
        }
        assertEquals("No window has the focus", failure.message)
    }

    @Test fun backFromTheTopWindowPassesAWindowThatTakesNoKeys() {
        showAPopUpThatTakesNoKeys()
        compose.waitForIdle()
        val _ = KeyToTheWindow.backFromTheTopWindow()
        compose.waitUntil(10_000) { backsOfThePage == 1 }
    }
}
