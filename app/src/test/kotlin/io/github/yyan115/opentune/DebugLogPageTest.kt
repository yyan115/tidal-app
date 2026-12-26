package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.DebugLogState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DebugLogPageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Fixes: Empty line in the debug log at which TalkBack stopped
    @Test fun theLineBetweenTheTwoPartsOfAShortLogIsSeenAndNotRead() {
        val entry = DebugLog.Entry(DebugLog.Category.PLAYER, 1_000, "started")
        val state = DebugLogState().also {
            it.header = listOf("Outputs: phone speaker")
            it.entries = listOf(entry)
        }
        compose.setContent { DebugLogContent(state) }
        val withoutWords = SemanticsMatcher("a text without words") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.all { it.isBlank() } == true
        }
        compose.onAllNodes(withoutWords).assertCountEquals(0)
        val above = compose.onNodeWithText("Outputs: phone speaker").getUnclippedBoundsInRoot()
        val below = compose.onNodeWithText("started", substring = true).getUnclippedBoundsInRoot()
        assertTrue("$above and $below", below.top - above.bottom > 10.dp)
    }
}
