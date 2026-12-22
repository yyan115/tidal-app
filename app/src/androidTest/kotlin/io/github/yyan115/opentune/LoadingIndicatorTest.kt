package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.DebugLogState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SearchScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A page that waits for its content shows the round spinner of the other pages, in the middle of
 * the empty area of the page. The search results, an album or a playlist, and the debug log showed
 * a thin line across the top.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LoadingIndicatorTest {
    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val album = Release("1", "Loading album", "Artist", null, type = ReleaseType.ALBUM)
    private val playlist = Release(
        "list-1",
        "Loading playlist",
        "TIDAL",
        null,
        type = ReleaseType.PLAYLIST
    )

    private fun bounds(matcher: SemanticsMatcher) =
        compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private val spinner = hasContentDescription("Loading")

    /** The header has 12 dp of space below its buttons, and the empty area starts under it. */
    private fun headerEnd() =
        bounds(hasTestTag("detail-header")).bottom + compose.density.run { 12.dp.toPx() }

    /** The only indicator on the page is the round spinner, with the name of every spinner. */
    private fun assertOnlyTheRoundSpinner() {
        val indicators = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertEquals("One indicator is on the page", 1, indicators.size)
        compose.onNode(spinner).assertIsDisplayed()
        val shape = bounds(spinner)
        assertEquals(
            "The spinner is round, so it is as wide as it is high",
            shape.width,
            shape.height,
            1f
        )
    }

    /** The spinner is in the middle of the area from [top] to the bottom of the page. */
    private fun assertInTheMiddle(top: Float, page: androidx.compose.ui.geometry.Rect) {
        val shape = bounds(spinner)
        assertEquals("Horizontally in the middle of the page", page.center.x, shape.center.x, 2f)
        assertEquals(
            "Vertically in the middle of the empty area, which is from $top to ${page.bottom}",
            (top + page.bottom) / 2,
            shape.center.y,
            3f
        )
        assertTrue("Not at the top of the page: $shape", shape.top > top)
    }

    private fun show(
        state: AppState,
        content: @androidx.compose.runtime.Composable (AppState) -> Unit
    ) {
        val shown = mutableStateOf(state)
        compose.setContent { OpenTuneTheme("dark") { content(shown.value) } }
        compose.waitForIdle()
    }

    @Test fun theSearchResultsShowTheSpinnerInTheMiddleBelowTheTabs() {
        show(AppState(signedIn = true, searchQuery = "number", searching = true)) {
            SearchScreen(it, model, {}, {})
        }
        compose.waitUntil(5_000) { compose.onAllNodes(spinner).fetchSemanticsNodes().isNotEmpty() }
        assertOnlyTheRoundSpinner()
        // The row of tabs, with its space above and below, is the last content above the area.
        val tabs =
            bounds(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        assertInTheMiddle(tabs.bottom, compose.onRoot().fetchSemanticsNode().boundsInRoot)
    }

    @Test fun theSearchResultsThatAreThereKeepThePageWithoutASpinner() {
        val songs = Fixtures.tracks(3)
        show(
            AppState(
                signedIn = true,
                searchQuery = "number",
                searching = true,
                search = SearchResult(tracks = songs)
            )
        ) { SearchScreen(it, model, {}, {}) }
        compose.onNodeWithText(songs.first().title, substring = true).assertIsDisplayed()
        assertEquals(
            "No indicator is drawn over the rows",
            0,
            compose.onAllNodes(spinner).fetchSemanticsNodes().size
        )
    }

    @Test fun anAlbumShowsTheSpinnerInTheMiddleBelowItsButtonsAndNoLine() {
        show(AppState(detail = album, detailLoading = true)) {
            DetailScreen(it, model, onMenu = { _, _ -> })
        }
        compose.waitUntil(5_000) { compose.onAllNodes(spinner).fetchSemanticsNodes().isNotEmpty() }
        assertOnlyTheRoundSpinner()
        assertInTheMiddle(headerEnd(), bounds(hasTestTag("detail-list")))
    }

    @Test fun aPlaylistOpenedWhileTidalWaitsShowsTheSpinnerUntilTheSongsArrive() {
        tidal.playlistItems.getOrPut("list-1") { java.util.concurrent.CopyOnWriteArrayList() }
            .addAll(listOf(11, 12, 13))
        compose.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        }
        compose.setContent {
            val state by model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") { DetailScreen(state, model, onMenu = { _, _ -> }) }
        }
        compose.waitUntil(10_000) { !model.state.value.settings.offline }
        tidal.hold = "playlists/"
        compose.runOnIdle { model.open(playlist) }
        compose.waitUntil(20_000) { tidal.waiting.get() > 0 }
        compose.waitUntil(5_000) { compose.onAllNodes(spinner).fetchSemanticsNodes().isNotEmpty() }
        assertOnlyTheRoundSpinner()
        assertInTheMiddle(headerEnd(), bounds(hasTestTag("detail-list")))
        tidal.hold = null
        compose.waitUntil(20_000) {
            compose.onAllNodes(
                hasText("Song 11", substring = true)
            ).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, compose.onAllNodes(spinner).fetchSemanticsNodes().size)
    }

    @Test fun theDebugLogShowsTheSpinnerInTheMiddleBelowTheSwitchWhileItLoads() {
        val state = DebugLogState()
        compose.setContent { OpenTuneTheme("dark") { DebugLogContent(state) } }
        compose.waitForIdle()
        assertOnlyTheRoundSpinner()
        val row = bounds(isToggleable())
        // The divider of 1 dp is below the row.
        assertInTheMiddle(
            row.bottom + compose.density.run {
                1.dp.toPx()
            },
            bounds(hasTestTag("debug-log"))
        )
    }
}
