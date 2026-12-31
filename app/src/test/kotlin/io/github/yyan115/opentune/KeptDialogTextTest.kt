package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTextReplacement
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.NameDialog
import io.github.yyan115.opentune.ui.NewPlaylistDialog
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What was typed into a dialog is still there when Android builds the screen again. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class KeptDialogTextTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val dialogs = listOf<Pair<String, @Composable () -> Unit>>(
        "name of a folder" to { NameDialog("New folder", "", "Create", {}, {}) },
        "name of a playlist" to { NewPlaylistDialog(false, { _, _ -> }, {}) }
    )

    // Fixes the kind (table): Typed text and open dialogs lost when the theme changes or Android ends the app
    @Test fun theTypedTextOfEveryDialogStays() {
        val restoration = StateRestorationTester(compose)
        var at by mutableIntStateOf(0)
        restoration.setContent {
            OpenTuneTheme("dark") { key(at) { dialogs[at].second() } }
        }
        val lost = dialogs.indices.filter { place ->
            compose.runOnIdle { at = place }
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).performTextReplacement("Long drives")
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            compose.onAllNodes(hasSetTextAction() and hasText("Long drives"))
                .fetchSemanticsNodes().isEmpty()
        }.map { dialogs[it].first }
        assertEquals(emptyList<String>(), lost)
    }
}
