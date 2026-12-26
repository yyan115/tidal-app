package io.github.yyan115.opentune

import android.app.Application
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.ScrobbleDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** What the fields of the scrobbling settings tell the keyboard about their text. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ScrobbleTokenKeyboardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** The kind of text that the field with the focus names to the keyboard. */
    private fun kindOf(field: SemanticsNodeInteraction): Int {
        field.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        val view = (field.fetchSemanticsNode().root as ViewRootForTest).view
        val told = EditorInfo()
        compose.runOnUiThread { view.onCreateInputConnection(told) }
        return told.inputType
    }

    @Test fun theKeyboardIsToldThatTheTokenIsAPassword() {
        // The playback service does not run here, and the app takes that as a player that is not
        // reachable.
        val application = ApplicationProvider.getApplicationContext<Application>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(application).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.setContent { OpenTuneTheme("dark") { ScrobbleDialog(Settings(), model, {}) } }
        val fields = compose.onAllNodes(hasSetTextAction())
        assertEquals(
            "The address of the server and the token",
            2,
            fields.fetchSemanticsNodes().size
        )
        // The type has no flag, so the keyboard corrects nothing either.
        val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertEquals("The token", password, kindOf(fields[1]))
        val address = kindOf(fields[0]) and InputType.TYPE_MASK_VARIATION
        assertEquals("The address", InputType.TYPE_TEXT_VARIATION_URI, address)
    }
}
