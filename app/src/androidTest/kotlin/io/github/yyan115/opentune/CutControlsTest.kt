package io.github.yyan115.opentune

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A list shows the last of its items in part. The text of such an item can lie in the part that is
 * not shown, and the accessibility check then finds no label for it, although the item has one.
 */
@RunWith(AndroidJUnit4::class)
class CutControlsTest {
    @get:Rule val compose = createComposeRule()

    @Before fun version() {
        assumeTrue(Build.VERSION.SDK_INT >= AccessibilityChecks.FIRST_VERSION)
    }

    /**
     * A list of 130 dp in which each item is 100 dp high and holds its text at its lower end, so
     * that the second item shows only its upper 30 dp, and with them none of its text.
     */
    private fun show(first: @Composable (Modifier) -> Unit) {
        compose.setContent {
            Box(Modifier.size(200.dp, 130.dp)) {
                LazyColumn {
                    item { first(Modifier.fillMaxWidth().height(100.dp)) }
                    item { Labelled("Second", Modifier.fillMaxWidth().height(100.dp)) }
                }
            }
        }
        compose.waitForIdle()
    }

    @Composable private fun Labelled(text: String, modifier: Modifier) {
        Box(modifier.clickable {}, contentAlignment = Alignment.BottomStart) { Text(text) }
    }

    @Test fun theCheckFindsNoLabelForAnItemWhoseTextTheEdgeCuts() {
        show { Labelled("First", it) }
        val raw = AccessibilityChecks.checked(compose)
        assertTrue(
            "The check reports the item that is cut, although it has a text: $raw",
            raw.any { it.check == "SpeakableTextPresentCheck" }
        )
    }

    @Test fun anItemThatTheEdgeCutsIsNotAFinding() {
        show { Labelled("First", it) }
        assertEquals(
            emptyList<AccessibilityChecks.Finding>(),
            AccessibilityChecks.findings(compose)
        )
    }

    @Test fun anItemWithNoTextThatIsWholeIsStillAFinding() {
        show { Box(it.clickable {}) }
        val found = AccessibilityChecks.findings(compose)
        assertEquals(
            "Only the item that is whole is reported: $found",
            1,
            found.count { it.check == "SpeakableTextPresentCheck" }
        )
        // The finding names its place on the screen, and up to Android 14 the window of the test
        // starts below the status bar.
        val top = compose.onRoot().fetchSemanticsNode().positionOnScreen.y
        assertTrue(
            "It is the first item, which starts at the top of the list, at $top: $found",
            found.single { it.check == "SpeakableTextPresentCheck" }.places.single().bounds.let {
                abs(it.top - top) <= 1 && it.height() > 0
            }
        )
    }
}
