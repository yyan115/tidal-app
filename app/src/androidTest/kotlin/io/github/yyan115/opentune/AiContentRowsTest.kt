package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AiGate
import io.github.yyan115.opentune.ui.LocalAiGate
import io.github.yyan115.opentune.ui.LocalQueueTrack
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageCard
import io.github.yyan115.opentune.ui.TrackRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A song or an album that TIDAL marks as AI-generated carries a tag. While the listener does not allow AI content, it is greyed out and not
 * available: a tap tells why and plays or opens nothing, and a swipe does not queue the song.
 */
@RunWith(AndroidJUnit4::class)
class AiContentRowsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Songs 2 and 4 are marked, songs 1 and 3 are not.
    private val songs = (1..4).map {
        Track(
            "$it",
            "Row song $it",
            "Row artist",
            "Album",
            "album",
            ai =
                it % 2 == 0
        )
    }
    private val albums =
        listOf(
            Release("a1", "Plain album", "Row artist"),
            Release("a2", "Marked album", "Row artist", ai = true)
        )
    private val played = mutableListOf<String>()
    private val menus = mutableListOf<String>()
    private val queued = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private var told = 0

    private fun show(allowed: Boolean) {
        compose.setContent {
            OpenTuneTheme("dark") {
                CompositionLocalProvider(
                    LocalAiGate provides AiGate(allowed) { told++ },
                    LocalQueueTrack provides { track: Track, _: Boolean ->
                        queued += track.id
                        Unit
                    }
                ) {
                    LazyColumn(Modifier.testTag("rows")) {
                        items(songs, key = Track::id) { track ->
                            TrackRow(track, onPlay = {
                                played +=
                                    track.id
                            }, onMenu = { menus += track.id })
                        }
                        items(albums, key = Release::id) { release ->
                            PageCard(release) {
                                opened +=
                                    release.id
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun markedSongsAndAlbumsCarryTheTagWhileAiContentIsAllowed() {
        show(allowed = true)
        compose.onAllNodesWithTag("ai-tag", useUnmergedTree = true).assertCountEquals(3)
        compose.onAllNodesWithTag("ai-blocked", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun markedSongsAndAlbumsCarryTheTagWhileAiContentIsNotAllowed() {
        show(allowed = false)
        compose.onAllNodesWithTag("ai-tag", useUnmergedTree = true).assertCountEquals(3)
        compose.onAllNodesWithTag("ai-blocked", useUnmergedTree = true).assertCountEquals(3)
    }

    @Test fun aMarkedSongPlaysWhileAiContentIsAllowed() {
        show(allowed = true)
        compose.onNodeWithText("Row song 2").performClick()
        compose.runOnIdle {
            assertEquals(listOf("2"), played)
            assertEquals(0, told)
        }
    }

    @Test fun aGreyedSongTellsWhyAndPlaysNothing() {
        show(allowed = false)
        compose.onNodeWithText("Row song 2").performClick()
        compose.runOnIdle {
            assertEquals(emptyList<String>(), played)
            assertEquals(1, told)
        }
        compose.onNodeWithText("Row song 1").performClick()
        compose.runOnIdle {
            assertEquals("A song without the mark plays", listOf("1"), played)
            assertEquals(1, told)
        }
    }

    @Test fun aSwipeQueuesOnlyTheSongsThatMayPlay() {
        show(allowed = false)
        compose.onNodeWithText("Row song 2").performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertEquals("A greyed song is not queued", emptyList<String>(), queued)
        }
        compose.onNodeWithText("Row song 1").performTouchInput { swipeRight() }
        compose.waitUntil(5_000) { queued == listOf("1") }
    }

    @Test fun theMenuOfAGreyedSongStillOpens() {
        show(allowed = false)
        compose.onNodeWithContentDescription("Options for Row song 2").performClick()
        compose.runOnIdle { assertEquals(listOf("2"), menus) }
    }

    @Test fun aGreyedAlbumTellsWhyAndDoesNotOpen() {
        show(allowed = false)
        compose.onNodeWithTag("rows").performScrollToNode(hasText("Marked album"))
        compose.onNodeWithText("Marked album").performClick()
        compose.runOnIdle {
            assertEquals(emptyList<String>(), opened)
            assertEquals(1, told)
        }
        compose.onNodeWithText("Plain album").performClick()
        compose.runOnIdle { assertEquals("An album without the mark opens", listOf("a1"), opened) }
    }

    @Test fun aMarkedAlbumOpensWhileAiContentIsAllowed() {
        show(allowed = true)
        compose.onNodeWithTag("rows").performScrollToNode(hasText("Marked album"))
        compose.onNodeWithText("Marked album").performClick()
        compose.runOnIdle {
            assertEquals(listOf("a2"), opened)
            assertEquals(0, told)
        }
    }

    @Test fun whatIsGreyedOutIsNotAvailableForAScreenReaderAndSaysWhy() {
        show(allowed = false)
        val greyed = compose.onAllNodesWithTag(
            "ai-blocked",
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertEquals(3, greyed.size)
        for (node in greyed) {
            assertEquals(
                true,
                node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)
            )
            assertEquals(
                "AI content is turned off in Settings",
                node.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription]
            )
        }
    }
}
