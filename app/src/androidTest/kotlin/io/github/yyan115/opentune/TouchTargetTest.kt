package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Contributor
import io.github.yyan115.opentune.core.Credit
import io.github.yyan115.opentune.ui.CreditsSheet
import io.github.yyan115.opentune.ui.CreditsUi
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The area that reacts to a touch is at least 48 dp wide and 48 dp high, the size that Android asks
 * for. The names in the credits sheet are 28 dp high and the link to the artist in the full player
 * is 32 dp high, and Compose widens the touch area of a control that is smaller than that. The test
 * holds the area that Android reports for the control, and a tap at the edge of the widened area.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TouchTargetTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val density get() = compose.density.density

    private fun assertWideEnough(what: String, node: SemanticsNode) {
        val touch = node.touchBoundsInRoot
        assertTrue(
            "$what is ${touch.width / density} dp wide and ${touch.height / density} dp high",
            touch.width >= 48 * density - 1f && touch.height >= 48 * density - 1f
        )
    }

    @Test fun theNamesInTheCreditsAreWideEnoughToTouch() {
        val tapped = mutableListOf<String>()
        compose.setContent {
            OpenTuneTheme("dark") {
                CreditsSheet(
                    CreditsUi(
                        "Some album",
                        loading = false,
                        credits = listOf(
                            Credit(
                                "Producer",
                                listOf(Contributor("Al", "1"), Contributor("Someone Else", "2"))
                            )
                        )
                    ),
                    {},
                    { tapped += it.name }
                )
            }
        }
        compose.waitForIdle()
        for (name in listOf("Al", "Someone Else")) {
            val node = compose.onNodeWithText(name).fetchSemanticsNode()
            assertWideEnough(name, node)
            // A tap 20 dp above the middle of the name is outside the name and inside the area.
            tapped.clear()
            compose.onNodeWithText(name).performTouchInput {
                click(Offset(center.x, center.y - 20 * density))
            }
            compose.waitForIdle()
            assertEquals("A tap above $name", listOf(name), tapped)
        }
    }

    @Test fun theRuleOfTheScreensFindsAControlThatIsNotWidened() {
        // A control of 30 dp on a screen where Compose does not widen small controls is as small
        // for a touch as it is drawn.
        compose.setContent {
            val base = LocalViewConfiguration.current
            val none = object : ViewConfiguration by base {
                override val minimumTouchTargetSize = DpSize.Zero
            }
            CompositionLocalProvider(LocalViewConfiguration provides none) {
                Box(
                    Modifier.size(30.dp).clickable {}.semantics {
                        contentDescription = "Small control"
                    }
                )
            }
        }
        val found = LayoutRules.problems(compose)
        assertTrue(
            "The control of 30 dp is found: $found",
            found.any { it.startsWith("touch area under 48 dp") }
        )
    }

    @Test fun theLinkToTheArtistInTheFullPlayerIsWideEnoughToTouch() {
        val case = ScreenCatalog.cases().first {
            it.screen == "NowPlayingScreen" &&
                it.state == "playing"
        }
        compose.setContent { OpenTuneTheme("dark") { case.content(model) } }
        compose.waitForIdle()
        val link = compose.onNodeWithTag("player-artist").fetchSemanticsNode()
        assertTrue("The artist is a link", hasClickAction().matches(link))
        assertWideEnough("The link to the artist", link)
    }
}
