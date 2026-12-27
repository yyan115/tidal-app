package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.ui.AppSheet
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A sheet opens whole. It does not stop half open, where its last rows are below the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
class AppSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aTallSheetShowsItsLastRow() {
        compose.setContent {
            OpenTuneTheme("dark") {
                AppSheet({}) {
                    Column { repeat(30) { Text("Row $it", Modifier.height(20.dp)) } }
                }
            }
        }
        compose.onNodeWithText("Row 29").assertIsDisplayed()
    }
}
