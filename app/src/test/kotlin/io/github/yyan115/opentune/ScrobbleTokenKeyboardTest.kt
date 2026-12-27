package io.github.yyan115.opentune

import android.app.Application
import android.os.Bundle
import android.os.Parcel
import android.provider.Settings.System
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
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
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * What the fields of the scrobbling settings tell the keyboard about their text, and that the token
 * is neither shown nor written into the saved state of the screen.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ScrobbleTokenKeyboardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** The kind of text that the field with the focus names to the keyboard. */
    private fun kindOf(field: SemanticsNodeInteraction): Int {
        field.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        val view = (field.fetchSemanticsNode().root as ViewRootForTest).view
        // A field starts to talk to the keyboard when its window has the focus, and Robolectric
        // gives it to no dialog.
        compose.runOnUiThread {
            ReflectionHelpers.callInstanceMethod<Unit>(
                view.viewTreeObserver,
                "dispatchOnWindowFocusChange",
                ClassParameter.from(Boolean::class.javaPrimitiveType, true)
            )
        }
        compose.waitForIdle()
        val told = EditorInfo()
        compose.runOnUiThread { view.onCreateInputConnection(told) }
        return told.inputType
    }

    private fun showFields(): SemanticsNodeInteractionCollection {
        // The playback service does not run here, and the app takes that as a player that is not
        // reachable.
        val application = ApplicationProvider.getApplicationContext<Application>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(application).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.setContent { OpenTuneTheme("dark") { ScrobbleDialog(Settings(), model, {}) } }
        return compose.onAllNodes(hasSetTextAction())
    }

    @Test fun theKeyboardIsToldThatTheTokenIsAPassword() {
        val fields = showFields()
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

    /**
     * The phone can be set to show the last letter of a password for a moment. A screen reader and
     * every other app with its rights read what the field tells about its text.
     */
    @Test fun noLetterOfTheTokenIsShownOrToldWhileItIsTyped() {
        System.putInt(compose.activity.contentResolver, System.TEXT_SHOW_PASSWORD, 1)
        val token = showFields()[1]
        token.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        for ((typed, letter) in "abc".withIndex()) {
            token.performTextInput(letter.toString())
            repeat(2) { compose.mainClock.advanceTimeByFrame() }
            val dots = "•".repeat(typed + 1)
            val config = token.fetchSemanticsNode().config
            assertEquals("Told", dots, config[SemanticsProperties.EditableText].text)
            val drawn = mutableListOf<TextLayoutResult>()
            compose.runOnUiThread {
                config[SemanticsActions.GetTextLayoutResult].action?.invoke(drawn)
            }
            assertEquals("Drawn", dots, drawn.single().layoutInput.text.text)
        }
    }

    /** The system keeps the saved state of a screen in a file. */
    @Test fun theTokenIsNotInTheSavedStateOfTheScreen() {
        showFields()[1].performTextInput("secret-token")
        compose.waitForIdle()
        val saved = Bundle()
        compose.runOnUiThread {
            InstrumentationRegistry.getInstrumentation()
                .callActivityOnSaveInstanceState(compose.activity, saved)
        }
        saved.putString("known", "known-text")
        val parcel = Parcel.obtain()
        saved.writeToParcel(parcel, 0)
        val written = String(parcel.marshall(), Charsets.ISO_8859_1)
        parcel.recycle()
        val found = listOf("known-text", "secret-token").filter { text ->
            listOf(Charsets.UTF_8, Charsets.UTF_16LE).any {
                String(text.toByteArray(it), Charsets.ISO_8859_1) in written
            }
        }
        assertEquals(listOf("known-text"), found)
    }
}
