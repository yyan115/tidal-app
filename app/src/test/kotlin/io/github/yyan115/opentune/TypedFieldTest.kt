package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import io.github.yyan115.opentune.ui.InWindow
import io.github.yyan115.opentune.ui.Windows
import io.github.yyan115.opentune.ui.typingInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A field that holds its own text, such as the one of a token, tells its window when the listener
 * types in it, so that a link that arrives late waits for it.
 */
@RunWith(RobolectricTestRunner::class)
class TypedFieldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aFieldThatHoldsItsOwnTextSaysThatTheListenerTypedInIt() {
        val window = Windows().window(Windows.Kind.Question) {}
        val stored = TextFieldState("a token that was stored before")
        compose.setContent {
            InWindow(window) {
                OutlinedSecureTextField(
                    stored,
                    Modifier.testTag("token"),
                    inputTransformation = typingInput()
                )
            }
        }
        compose.waitForIdle()
        assertEquals("A stored token is not typed", false, window.typed)
        compose.onNodeWithTag("token").performTextInput("x")
        compose.waitForIdle()
        assertEquals(true, window.typed)
    }
}
