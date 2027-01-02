package io.github.yyan115.opentune

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.ui.OpenTuneIcons
import io.github.yyan115.opentune.ui.TaggedTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The rules are tested on screens that break them, because a rule that finds nothing would also
 * pass on a screen that is fine.
 */
@RunWith(AndroidJUnit4::class)
class LayoutRulesTest {
    @get:Rule val compose = createComposeRule()
    private var density = 1f

    private fun problems(content: @androidx.compose.runtime.Composable () -> Unit): List<String> {
        // The theme gives the sample texts a size. Compose reports the places of the letters of a
        // text without a size on another scale.
        compose.setContent {
            density = LocalDensity.current.density
            MaterialTheme { content() }
        }
        compose.waitForIdle()
        return LayoutRules.problems(compose)
    }

    @Test fun aGoodScreenHasNoProblem() {
        val found = problems {
            Box(Modifier.fillMaxSize()) {
                Text("Title")
                Box(Modifier.offset(y = 60.dp).size(60.dp).clickable { }) { Text("Play") }
                Icon(
                    OpenTuneIcons.Close,
                    "Close",
                    Modifier.offset(y = 140.dp).size(48.dp).clickable {
                    }
                )
            }
        }
        assertEquals(emptyList<String>(), found)
    }

    /** A button whose lower half lies below the edge of a screen of 300 dp. */
    @androidx.compose.runtime.Composable
    private fun LowScreen(page: Modifier) = Box(Modifier.size(300.dp).testTag("matrix-screen")) {
        Column(page) {
            Spacer(Modifier.size(270.dp))
            Box(Modifier.size(60.dp).clickable { }) { Text("Play") }
        }
    }

    @Test fun aControlThatTheEdgeCutsIsFoundWhenNothingBringsItUp() {
        val unbounded = Modifier.wrapContentHeight(Alignment.Top, unbounded = true)
        val found = problems { LowScreen(unbounded) }
        assertEquals("$found", 1, found.count { "cut by the edge" in it && "\"Play\"" in it })
    }

    @Test fun aControlThatGetsNoRoomOnALowPageIsFound() {
        val found = problems {
            Column(Modifier.size(300.dp)) {
                Spacer(Modifier.size(300.dp))
                Box(Modifier.size(60.dp).clickable { }) { Text("Play") }
            }
        }
        assertEquals("$found", 1, found.count { "cut by the edge" in it && "\"Play\"" in it })
    }

    @Test fun aControlBelowTheEdgeOfAPageThatScrollsIsNoProblem() {
        val found = problems { LowScreen(Modifier.verticalScroll(rememberScrollState())) }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theTagsBeforeTheFirstWordOfAWrappedTitleAreNoProblem() {
        val found = problems {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.width(120.dp)) {
                    TaggedTitle(
                        "Album number 1",
                        explicit = true,
                        ai = true,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun aTagThatLiesOnTheWordsOfATitleIsFound() {
        val found = problems {
            Box(Modifier.fillMaxSize()) {
                Text("The title of an album")
                Text("AI", Modifier.offset(x = 20.dp).testTag("ai-tag"))
            }
        }
        assertTrue("An overlap is reported: $found", found.any { it.startsWith("overlap") })
    }

    @Test fun textThatLiesOnTextIsFound() {
        val found = problems {
            Box(Modifier.fillMaxSize()) {
                Text("First line of the title")
                Text("Second line of the title")
            }
        }
        assertTrue("An overlap is reported: $found", found.any { it.startsWith("overlap") })
    }

    @Test fun textBeyondTheEdgeOfTheScreenIsFound() {
        // The text starts a short way before the right edge of the screen, whatever the width of
        // the screen is.
        val found = problems {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Text(
                    "A text that starts near the right edge and runs beyond it",
                    Modifier.offset(x = maxWidth - 60.dp),
                    softWrap = false
                )
            }
        }
        assertTrue(
            "A text outside the screen is reported: $found",
            found.any { it.startsWith("outside the screen") }
        )
    }

    @Test fun twoControlsOnTopOfEachOtherAreFound() {
        val found = problems {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(60.dp).clickable { }) { Text("Save") }
                Box(Modifier.offset(x = 10.dp).size(60.dp).clickable { }) { Text("Share") }
            }
        }
        assertTrue(
            "Controls on each other are reported: $found",
            found.any { it.startsWith("controls on top of each other") }
        )
    }

    @Test fun textThatRunsPastTheBoxOfTheScreenIsFoundEvenWhenTheWindowIsLarger() {
        // The text ends inside the narrowest window of a phone, 320 dp, so that only the box can
        // make it lie outside the screen.
        val found = problems {
            // The window is as large as its content, so the box stands in one that fills the phone.
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(100.dp).testTag("matrix-screen")) {
                    Text(
                        "Wider than the box around it",
                        Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                    )
                }
            }
        }
        assertTrue(
            "A text past the box is reported: $found",
            found.any { it.startsWith("outside the screen") }
        )
    }

    @Test fun aControlWithNoNameIsFound() {
        val found = problems {
            Box(Modifier.fillMaxSize()) {
                Icon(OpenTuneIcons.Close, null, Modifier.size(48.dp).clickable { })
            }
        }
        assertTrue(
            "A control without a name is reported: $found",
            found.any { it.startsWith("a control with no name") }
        )
    }
}
