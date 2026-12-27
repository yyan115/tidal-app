package io.github.yyan115.opentune

import android.content.ComponentName
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.window.Popup
import io.github.yyan115.opentune.ui.AppDialog
import io.github.yyan115.opentune.ui.AppSheet
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A tap makes no sound, because it would be heard in the music. The theme of the app switches the
 * sound off for every view, and each window has a view of its own.
 */
@RunWith(RobolectricTestRunner::class)
class TouchSoundsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun viewOf(text: String): View =
        (compose.onNodeWithText(text).fetchSemanticsNode().root as ViewRootForTest).view

    /** The activity of the tests has a theme of its own. */
    private fun assertSilent(window: String, content: @Composable () -> Unit) {
        compose.runOnUiThread { compose.activity.setTheme(R.style.Theme_OpenTune) }
        compose.setContent { OpenTuneTheme("dark") { content() } }
        assertFalse(
            "A tap in the $window makes a sound. The theme Theme.OpenTune has to set " +
                "android:soundEffectsEnabled to false",
            viewOf("Text").isSoundEffectsEnabled
        )
    }

    @Test fun theScreensOfTheAppHaveThisTheme() {
        val name = ComponentName(compose.activity, MainActivity::class.java)
        val activity = compose.activity.packageManager.getActivityInfo(name, 0)
        assertEquals(
            "MainActivity has another theme than the one that the other tests look at",
            R.style.Theme_OpenTune,
            activity.themeResource
        )
    }

    @Test fun aScreenIsSilent() = assertSilent("screen") { Text("Text") }

    @Test fun aDialogIsSilent() = assertSilent("dialog") {
        AppDialog(onDismissRequest = {}, title = { Text("Text") }, confirmButton = {})
    }

    @Test fun aSheetIsSilent() = assertSilent("sheet") { AppSheet({}) { Text("Text") } }

    @Test fun aMenuIsSilent() = assertSilent("menu") { Popup { Text("Text") } }
}
