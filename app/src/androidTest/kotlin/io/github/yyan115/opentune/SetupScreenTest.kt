package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SetupScreen
import io.github.yyan115.opentune.ui.appThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The permissions page that follows the first sign-in. */
@RunWith(AndroidJUnit4::class)
class SetupScreenTest {
    @get:Rule val compose = createComposeRule()
    private var continued = 0

    private fun show(folder: String = "", themeId: String = "dark", fontScale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale)
            ) {
                OpenTuneTheme(themeId) {
                    SetupScreen(folder, onFolderPicked = { }, onContinue = { continued++ })
                }
            }
        }
    }

    @Test fun thePageNamesWhatItAsksFor() {
        show()
        compose.onNodeWithText("Permissions").assertIsDisplayed()
        compose.onNodeWithText("OpenTune requires the following permissions.").assertIsDisplayed()
        compose.onNodeWithText("Required").assertIsDisplayed()
        compose.onAllNodesWithText("Required for downloads").assertCountEquals(0)
        compose.onNodeWithText("Download folder").assertIsDisplayed()
        compose.onNodeWithText("Saved to Music/OpenTune").assertIsDisplayed()
        compose.onNodeWithTag("setup-folder").assertIsDisplayed()
        compose.onNodeWithText("Change").assertIsDisplayed()
    }

    @Test fun theOptionalPermissionsAreThoseThatThisAndroidHas() {
        show()
        // The links of TIDAL can be given to an app from Android 12, and notifications are asked for from Android 13.
        compose.onAllNodesWithText("Optional").assertCountEquals(
            if (Build.VERSION.SDK_INT >=
                31
            ) {
                1
            } else {
                0
            }
        )
        compose.onAllNodesWithText("App links").assertCountEquals(
            if (Build.VERSION.SDK_INT >=
                31
            ) {
                1
            } else {
                0
            }
        )
        compose.onAllNodesWithText("Notifications").assertCountEquals(
            if (Build.VERSION.SDK_INT >=
                33
            ) {
                1
            } else {
                0
            }
        )
        compose.onAllNodesWithText("Shows download progress").assertCountEquals(
            if (Build.VERSION.SDK_INT >=
                33
            ) {
                1
            } else {
                0
            }
        )
    }

    @Test fun aChosenFolderReplacesTheDefaultText() {
        show(
            folder =
                "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FLossless"
        )
        compose.onNodeWithText("Saved to Music/Lossless").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Saved to Music/OpenTune").assertCountEquals(0)
    }

    @Test fun continuingNeedsNoChoice() {
        show()
        compose.onNodeWithTag("setup-continue").performScrollTo().performClick()
        assertEquals(1, continued)
    }

    @Test fun thePageCanBeReadInEveryThemeAndAtTheLargestTextSize() {
        val theme = mutableStateOf(appThemes.first().id)
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 2f)
            ) {
                OpenTuneTheme(theme.value) {
                    SetupScreen("", onFolderPicked = { }, onContinue = { })
                }
            }
        }
        for (item in appThemes) {
            theme.value = item.id
            compose.waitForIdle()
            val problems = Readability.problems(compose)
            assertTrue(
                "The permissions page is hard to read in ${item.id}: $problems",
                problems.isEmpty()
            )
        }
    }
}
