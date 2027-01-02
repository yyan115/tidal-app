package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.ui.AddSongsSheet
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.DebugLogState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.LicenceDocumentContent
import io.github.yyan115.opentune.ui.LicencesContent
import io.github.yyan115.opentune.ui.ListenScreen
import io.github.yyan115.opentune.ui.LoadingArea
import io.github.yyan115.opentune.ui.LyricsPanel
import io.github.yyan115.opentune.ui.LyricsStatus
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageScreen
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.SearchScreen
import io.github.yyan115.opentune.ui.loadingItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A page that waits for its content shows the round spinner of the other pages, in the middle of
 * the empty area of the page. The search results, an album or a playlist, and the debug log showed
 * a thin line across the top. The pages of TIDAL, Home, the library and the licences showed the
 * spinner at their top.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LoadingIndicatorTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val pages get() = ViewModelProvider(compose.activity)[PagesViewModel::class.java]
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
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

    /**
     * The lower end of the room that a control takes in its row. Compose gives a small button the
     * room of its touch area, 48 dp, and draws the button in the middle of it, so the row ends
     * below the button that is drawn.
     */
    private fun endOfTheRoomOf(matcher: SemanticsMatcher) =
        compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode()
            .touchBoundsInRoot.bottom

    /** The header has 12 dp of space below its buttons, and the empty area starts under it. */
    private fun headerEnd() =
        bounds(hasTestTag("detail-header")).bottom + compose.density.run { 12.dp.toPx() }

    /**
     * The only indicator on the page is the round spinner, with the name of every spinner. The
     * arrow of a pull to refresh stands above the page until a pull brings it down. It shows how
     * far the pull is, so it is no indicator of a page that waits.
     */
    private fun assertOnlyTheRoundSpinner() {
        val indicators = compose.onAllNodes(
            hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate),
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

    /**
     * The spinner is in the middle of the area from [top] to the bottom of the page. The place is
     * a whole pixel, so it is up to one pixel off. More is a mistake in dp, which is as small as
     * two pixels on the screen of the checks.
     */
    private fun assertInTheMiddle(top: Float, page: androidx.compose.ui.geometry.Rect) {
        val shape = bounds(spinner)
        assertEquals("Horizontally in the middle of the page", page.center.x, shape.center.x, 1f)
        assertEquals(
            "Vertically in the middle of the empty area, which is from $top to ${page.bottom}",
            (top + page.bottom) / 2,
            shape.center.y,
            1f
        )
        assertTrue("Not at the top of the page: $shape", shape.top > top)
    }

    private fun awaitSpinner() = compose.waitUntilWhileThePhoneRuns(5_000) {
        compose.onAllNodes(spinner).fetchSemanticsNodes().isNotEmpty()
    }

    /** The app is online, and the pages of TIDAL wait for their answers until the hold ends. */
    private fun holdThePages() {
        app.library.clearCache(tidal.userId)
        compose.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        }
        compose.waitUntil(10_000) { !model.state.value.settings.offline }
        tidal.hold = "pages/"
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
        awaitSpinner()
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
        show(AppState(opened = Fixtures.opened(album, loading = true))) {
            DetailScreen(it, model, onMenu = { _, _ -> })
        }
        awaitSpinner()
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
        tidal.hold = "playlists/list-1"
        compose.runOnIdle { model.open(playlist) }
        compose.waitUntil(20_000) { tidal.waiting.get() > 0 }
        awaitSpinner()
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

    @Test fun aPageOfTidalShowsTheSpinnerInItsMiddleUntilItsContentArrives() {
        holdThePages()
        tidal.pages = { _, _ -> """{"title":"The loaded page","rows":[]}""" }
        val routes = listOf(
            PageRoute.album("1"),
            PageRoute.artist("1"),
            PageRoute.mix("1"),
            PageRoute.path("pages/radio")
        )
        val route = mutableStateOf(routes.first())
        compose.setContent {
            OpenTuneTheme("dark") {
                PageScreen(route.value, AppState(signedIn = true), model, pages) {}
            }
        }
        for (next in routes) {
            compose.runOnIdle { route.value = next }
            compose.waitForIdle()
            awaitSpinner()
            assertOnlyTheRoundSpinner()
            val page = bounds(hasTestTag("page-list"))
            assertInTheMiddle(page.top, page)
        }
        tidal.hold = null
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasText("The loaded page")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, compose.onAllNodes(spinner).fetchSemanticsNodes().size)
    }

    @Test fun homeShowsTheSpinnerInTheMiddleOfTheAreaThatItsRowsLeave() {
        holdThePages()
        val state = mutableStateOf(AppState(signedIn = true))
        compose.setContent {
            OpenTuneTheme("dark") { ListenScreen(state.value, model, {}, {}, {}, {}, {}, {}) }
        }
        awaitSpinner()
        assertOnlyTheRoundSpinner()
        val page = bounds(hasTestTag("home-list"))
        assertInTheMiddle(page.top, page)
        val song = Fixtures.tracks(1, files = true)
        compose.runOnIdle { state.value = AppState(signedIn = true, local = song) }
        compose.waitForIdle()
        assertOnlyTheRoundSpinner()
        val row = compose.onNode(hasText(song.first().title) and hasClickAction())
        assertInTheMiddle(row.fetchSemanticsNode().boundsInRoot.bottom, page)
    }

    @Test fun theMixesOfTheLibraryShowTheSpinnerInTheMiddleBelowTheTabs() {
        holdThePages()
        show(AppState(signedIn = true)) { LibraryScreen(it, model, {}, {}, {}, 4, {}) }
        awaitSpinner()
        assertOnlyTheRoundSpinner()
        assertInTheMiddle(
            bounds(hasTestTag("library-filters")).bottom,
            bounds(hasTestTag("library-list"))
        )
    }

    @Test fun aTabOfTheLibraryShowsTheSpinnerInTheMiddleWhileItLoadsForTheFirstTime() {
        val filter = mutableIntStateOf(0)
        show(AppState(signedIn = true, syncing = true)) {
            LibraryScreen(it, model, {}, {}, {}, filter.intValue, {})
        }
        // The last row above the area is the number of the songs with its buttons, or the search
        // field. Each has 8 dp of space below it.
        val rows = listOf(hasTestTag("shuffle-all"), hasSetTextAction(), hasSetTextAction())
        rows.forEachIndexed { tab, row ->
            compose.runOnIdle { filter.intValue = tab }
            compose.waitForIdle()
            awaitSpinner()
            assertOnlyTheRoundSpinner()
            assertInTheMiddle(
                endOfTheRoomOf(row) + compose.density.run { 8.dp.toPx() },
                bounds(hasTestTag("library-list"))
            )
        }
    }

    @Test fun aPageThatIsNoListShowsTheSpinnerInItsMiddle() {
        val waiting = listOf<@androidx.compose.runtime.Composable () -> Unit>(
            { LoadingArea() },
            { LicencesContent(null) {} },
            { LicenceDocumentContent(null) },
            { LyricsPanel(AppState(lyricsStatus = LyricsStatus.Loading), model) }
        )
        val shown = mutableIntStateOf(0)
        compose.setContent { OpenTuneTheme("dark") { waiting[shown.intValue]() } }
        for (number in waiting.indices) {
            compose.runOnIdle { shown.intValue = number }
            compose.waitForIdle()
            assertOnlyTheRoundSpinner()
            val page = compose.onRoot().fetchSemanticsNode().boundsInRoot
            assertInTheMiddle(page.top, page)
        }
    }

    @Test fun aListWithoutRoomKeepsTheSpinnerBelowItsLastRowAndHasAnEnd() {
        compose.setContent {
            OpenTuneTheme("dark") {
                Box(Modifier.size(300.dp, 400.dp)) {
                    LazyColumn(Modifier.fillMaxSize().testTag("full-list")) {
                        item {
                            Spacer(Modifier.fillMaxWidth().height(350.dp).testTag("full-rows"))
                        }
                        loadingItem()
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue(
            "Below the rows",
            bounds(spinner).top > bounds(hasTestTag("full-rows")).bottom
        )
        repeat(5) { compose.onNodeWithTag("full-list").performTouchInput { swipeUp() } }
        compose.waitForIdle()
        assertOnlyTheRoundSpinner()
        assertInTheMiddle(
            bounds(hasTestTag("full-rows")).bottom,
            bounds(hasTestTag("full-list"))
        )
    }

    private fun count(text: Int) =
        compose.onAllNodes(hasText(compose.activity.getString(text))).fetchSemanticsNodes().size

    @Test fun theSearchWaitsFromTheFirstLetterOnAndSaysOnlyThenThatNothingWasFound() {
        val state = mutableStateOf(
            AppState(signedIn = true, searchQuery = "n", library = Fixtures.library)
        )
        compose.setContent { OpenTuneTheme("dark") { SearchScreen(state.value, model, {}, {}) } }
        awaitSpinner()
        assertOnlyTheRoundSpinner()
        assertEquals("Before the answer", 0, count(R.string.search_none))
        compose.runOnIdle { state.value = state.value.copy(search = SearchResult(query = "n")) }
        compose.waitForIdle()
        assertEquals("After the answer", 1, count(R.string.search_none))
        assertEquals(0, compose.onAllNodes(spinner).fetchSemanticsNodes().size)
        compose.runOnIdle { state.value = state.value.copy(searchQuery = "nu") }
        awaitSpinner()
        assertEquals("The next letter asks again", 0, count(R.string.search_none))
    }

    @Test fun thePlaylistsAndAnOpenFolderShowTheSpinnerAndNotThatTheyAreEmpty() {
        val state = mutableStateOf(AppState(signedIn = true, syncing = true))
        compose.setContent {
            OpenTuneTheme("dark") { LibraryScreen(state.value, model, {}, {}, {}, 3, {}) }
        }
        awaitSpinner()
        assertOnlyTheRoundSpinner()
        assertEquals("The playlists load", 0, count(R.string.playlist_none))
        val folder = Release("folder-1", "A folder", "", null, type = ReleaseType.FOLDER)
        val top = mapOf(TidalClient.ROOT_FOLDER to listOf(folder))
        compose.runOnIdle { state.value = AppState(signedIn = true, folders = top) }
        compose.onNodeWithText(folder.title).performClick()
        awaitSpinner()
        assertOnlyTheRoundSpinner()
        assertEquals("The folder loads", 0, count(R.string.folder_empty))
        compose.runOnIdle {
            state.value = state.value.copy(folders = top + (folder.id to emptyList()))
        }
        compose.waitForIdle()
        assertEquals("The folder is empty", 1, count(R.string.folder_empty))
        assertEquals(0, compose.onAllNodes(spinner).fetchSemanticsNodes().size)
    }

    @Test fun theSheetThatAddsSongsShowsTheSpinnerWhileItSearches() {
        holdThePages()
        tidal.hold = "search"
        compose.setContent {
            OpenTuneTheme("dark") {
                AddSongsSheet(
                    playlist,
                    AppState(signedIn = true, library = Fixtures.library),
                    model
                ) {}
            }
        }
        // The text is set without the keyboard, which a test that types has to close again.
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.SetText) {
            val _ = it(AnnotatedString("number"))
        }
        awaitSpinner()
        // The search is on its way, so the spinner is the one that waits for its answer.
        compose.waitUntil(20_000) { tidal.waiting.get() > 0 }
        assertOnlyTheRoundSpinner()
        assertEquals("Before the answer", 0, count(R.string.search_no_tracks))
        tidal.hold = null
        compose.waitUntil(20_000) { count(R.string.search_no_tracks) == 1 }
        assertEquals(0, compose.onAllNodes(spinner).fetchSemanticsNodes().size)
    }
}
