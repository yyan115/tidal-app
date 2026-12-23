package io.github.yyan115.opentune

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The accessibility checks read a Compose screen on the build machine, so the picture tests hold
 * every screen to them, and a text that an edge hides is no reason for a finding. The cards of
 * these tests are 100 dp high, with the title in the upper half and the artist in the lower half.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccessibilityChecksTest {
    @get:Rule(order = -1)
    val checks = ChecksOnTheBuildMachine()

    @get:Rule val compose = createComposeRule()

    private fun found(check: String): List<AccessibilityChecks.Finding> {
        compose.waitForIdle()
        return AccessibilityChecks.findings(compose).filter { it.check == check }
    }

    @Composable private fun Card(title: String, artist: String?) {
        Column(Modifier.fillMaxWidth().height(100.dp).clickable {}) {
            Text(title, Modifier.height(50.dp))
            if (artist != null) Text(artist, Modifier.height(50.dp))
        }
    }

    /** A list that shows [height] dp of the [cards], each with its title and its artist. */
    private fun list(height: Int, vararg cards: Pair<String, String?>) = compose.setContent {
        Box(Modifier.size(200.dp, height.dp)) {
            LazyColumn { cards.forEach { (title, artist) -> item { Card(title, artist) } } }
        }
    }

    @Test fun aControlWithNoLabelIsFound() {
        compose.setContent { Box(Modifier.size(60.dp).clickable {}) }
        assertEquals(1, found(NO_TEXT).size)
    }

    @Test fun twoControlsWithTheSameWordsAreFoundWithThePlaceOfEach() {
        list(300, "One" to "Artist", "Two" to "Artist", "One" to "Artist")
        val finding = found(SAME_WORDS).single()
        assertEquals("Both places: $finding", 2, finding.places.size)
        assertEquals(
            "The first and the third card",
            200 * compose.density.density,
            (finding.places[1].bounds.top - finding.places[0].bounds.top).toFloat(),
            1f
        )
    }

    @Test fun aCardWhoseArtistTheEdgeHidesIsNotTakenForACardWithTheSameTitle() {
        list(140, "One" to null, "One" to "Artist")
        assertEquals(emptyList<AccessibilityChecks.Finding>(), found(SAME_WORDS))
    }

    @Test fun aCardThatTheEdgeCutsWithoutHidingATextIsStillJudged() {
        list(180, "One" to "Artist", "One" to "Artist")
        assertEquals(1, found(SAME_WORDS).size)
    }

    @Test fun twoWholeCardsAreFoundAlsoWhenACutCardComesBeforeThem() {
        compose.setContent {
            Column {
                Box(Modifier.size(200.dp, 40.dp)) { LazyColumn { item { Card("One", "Artist") } } }
                Spacer(Modifier.height(10.dp))
                Card("One", null)
                Card("One", null)
            }
        }
        assertEquals(1, found(SAME_WORDS).size)
    }

    @Test fun aCardWithTextsThatAreAllHiddenIsNotTakenForACardWithNoText() {
        compose.setContent {
            Box(Modifier.size(200.dp, 40.dp)) {
                LazyColumn {
                    item {
                        Column(Modifier.fillMaxWidth().height(100.dp).clickable {}) {
                            Spacer(Modifier.height(60.dp))
                            Text("One")
                        }
                    }
                }
            }
        }
        assertTrue(found(NO_TEXT).isEmpty())
    }

    @Test fun aCutControlWithNoTextAnywhereIsFound() {
        compose.setContent {
            Box(Modifier.size(200.dp, 60.dp)) {
                LazyColumn { item { Box(Modifier.fillMaxWidth().height(100.dp).clickable {}) } }
            }
        }
        assertEquals(1, found(NO_TEXT).size)
    }

    private companion object {
        const val NO_TEXT = "SpeakableTextPresentCheck"
        const val SAME_WORDS = "DuplicateSpeakableTextCheck"
    }
}
