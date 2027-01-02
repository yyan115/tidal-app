package io.github.yyan115.opentune

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.companion.DialogActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A reading of the colours says nothing about the app while a window of the system or of another
 * app lies over it. The reading then ends with the name of that window. On either side of it, the
 * same reading finds the one text of the page that is hard to read, and only that one.
 */
@RunWith(AndroidJUnit4::class)
class OtherWindowOverTheAppTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val otherApp = InstrumentationRegistry.getInstrumentation().context.packageName
    private val dialog = "$otherApp/${DialogActivity::class.java.name}"

    @Before fun showAPage() {
        compose.setContent {
            Column(Modifier.fillMaxSize().background(Color(0xFF0F1012)).padding(48.dp)) {
                Text("Easy to read", color = Color(0xFFA2A7AF))
                Text("Hard to read", color = Color(0xFF2A2C30))
            }
        }
        // The page is on the display before another app lies over it.
        check(DisplayPicture.drawFrame(compose, 15_000)) { "The page drew nothing" }
    }

    @After fun waitAsLongAsEveryTestDoes() {
        DisplayPicture.patienceMillis = DisplayPicture.PATIENCE_MILLIS
    }

    private fun assertOnlyTheHardTextIsFound() {
        val problems = Readability.problems(compose)
        assertEquals("$problems", listOf("Hard to read"), problems.map { it.split('"')[1] })
    }

    /** Runs [during] under the dialog of the other app, which stays until the test ends it. */
    private fun underTheDialog(during: () -> Unit) {
        DialogActivity.over(context, otherApp, STAYS_MILLIS) {
            compose.waitUntil(10_000) { ScreenWindows.overTheApp().any { it.owner == otherApp } }
            during()
        }
    }

    @Test fun aDialogOfAnotherAppIsNamedAndNoColourIsRead() {
        assertOnlyTheHardTextIsFound()
        underTheDialog {
            DisplayPicture.patienceMillis = 1_000
            val end =
                assertThrows(OtherWindowOverTheApp::class.java) {
                    val _ = Readability.problems(compose)
                }
            assertEquals(
                "The app cannot be seen, so none of its colours was read. " +
                    "Over it lies the window \"$dialog\" of $otherApp",
                end.message
            )
        }
        compose.waitUntil(15_000) { ScreenWindows.overTheApp().isEmpty() }
        assertOnlyTheHardTextIsFound()
    }

    @Test fun aDialogThatGoesByItselfIsWaitedFor() {
        underTheDialog {
            // The dialog goes a second from now, while the colours are read.
            context.startActivity(DialogActivity.start(otherApp, 1_000))
            assertOnlyTheHardTextIsFound()
        }
    }

    private companion object {
        // Longer than any of these tests, which end the dialog themselves.
        const val STAYS_MILLIS = 60_000
    }
}
