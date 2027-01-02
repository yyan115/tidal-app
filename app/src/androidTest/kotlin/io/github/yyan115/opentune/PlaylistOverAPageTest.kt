package io.github.yyan115.opentune

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * A listener goes from Home to all playlists of a row and opens one of them, as TIDAL sends the
 * rows: the row on Home holds the first playlists, and "View all" opens the page with the rest.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistOverAPageTest {
    private fun playlists(numbers: IntRange) = numbers.joinToString(",") {
        """{"uuid":"list-$it","title":"Hit list $it"}"""
    }

    private fun page(title: String, more: String, numbers: IntRange) =
        """{"title":"$title","rows":[{"modules":[{"id":"hits","type":"PLAYLIST_LIST",
            "title":"The hits",$more"pagedList":{"totalNumberOfItems":${numbers.count()},
            "items":[${playlists(numbers)}]}}]}]}"""

    private val answers = mapOf(
        "pages/home" to
            page("Home", """"showMore":{"apiPath":"pages/all-hits","title":"View all"},""", 1..3),
        "pages/all-hits" to page("The hits", "", 1..30),
        "pages/artist" to page("Artist", "", 1..2)
    )
    private val tidal = FakeTidal().apply {
        pages = { path, _ -> answers[path] }
        for (number in 1..30) {
            playlistItems["list-$number"] = CopyOnWriteArrayList(List(40) { 100 * number + it })
        }
    }
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    /** The first screen is Home, without a page of an earlier test. */
    private val onHome = object : ExternalResource() {
        override fun before() {
            app.library.clearCache(tidal.userId)
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false)
            }
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(onHome).around(SmallScreen()).around(screen)
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]

    private fun waitFor(tag: String) = screen.waitUntil(20_000) {
        screen.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    /**
     * How far below the top of its list a row is, which is the place that the listener scrolled to.
     * A place within the window would not do: after Activity.recreate() Android 15 lays the new
     * screen inside the bars of the system, so the content of the window begins lower while every
     * row stays where it is on the screen.
     */
    private fun placeOf(row: String, list: String) =
        screen.onNode(hasText(row)).fetchSemanticsNode().positionInRoot.y -
            screen.onNodeWithTag(list).fetchSemanticsNode().positionInRoot.y

    private fun openAllHits() {
        waitFor("home-list")
        val all = app.getString(R.string.action_view_all)
        screen.waitUntil(20_000) {
            screen.onAllNodes(hasText("The hits")).fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithTag("home-list").performScrollToNode(hasText(all))
        screen.onNodeWithText(all).performClick()
        waitFor("page-list")
        screen.waitUntil(20_000) {
            screen.onAllNodes(hasText("Hit list 1")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** The playlist with this number is on the screen, with its songs. */
    private fun assertPlaylist(number: Int) {
        val title = hasText("Hit list $number") and hasAnyAncestor(hasTestTag("detail-header"))
        waitFor("detail-list")
        screen.onNodeWithTag("detail-list").performScrollToIndex(0)
        // The cover fills a low screen, and the title is below it.
        screen.onNode(title).performScrollTo().assertIsDisplayed()
        val song = hasText("Song ${100 * number}")
        // The songs stand below the cover, so a small screen shows none of them yet.
        screen.waitUntil(20_000) { model.state.value.detailTracks.size == 40 }
        screen.onNodeWithTag("detail-list").performScrollToNode(song)
        screen.onNode(song).assertIsDisplayed()
    }

    private fun back() {
        screen.onNodeWithContentDescription(app.getString(R.string.action_back)).performClick()
        screen.waitForIdle()
    }

    // Fixes: Playlist opening behind the page that it was tapped on
    @Test fun aPlaylistOfViewAllOpensAtOnceAndBackLeadsTheSameWay() {
        openAllHits()
        screen.onNodeWithTag("page-list").performScrollToNode(hasText("Hit list 28"))
        val place = placeOf("Hit list 28", "page-list")
        screen.onNodeWithText("Hit list 28").performClick()
        assertPlaylist(28)
        back()
        waitFor("page-list")
        assertEquals("The page is where it was", place, placeOf("Hit list 28", "page-list"), 1f)
        back()
        waitFor("home-list")
        assertEquals(null, model.state.value.opened.top)
    }

    /**
     * A playlist, the artist of a song and a playlist of that artist lie over each other. The
     * screen is built again in between, as after a change of the theme.
     */
    @Test fun twoPlaylistsWithAPageBetweenThemKeepTheirOrderAndTheirSongs() {
        openAllHits()
        screen.onNodeWithText("Hit list 1").performClick()
        assertPlaylist(1)
        screen.onNodeWithTag("detail-list").performScrollToNode(hasText("Song 135"))
        val place = placeOf("Song 135", "detail-list")
        screen.runOnIdle { model.open(Release("7", "Artist 7", "", type = ReleaseType.ARTIST)) }
        waitFor("page-list")
        screen.waitUntil(20_000) {
            screen.onAllNodes(hasText("Hit list 2")).fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithText("Hit list 2").performClick()
        assertPlaylist(2)
        screen.activityRule.scenario.recreate()
        assertPlaylist(2)
        val asked = tidal.log.count { "playlists/list-1/items" in it }
        back()
        waitFor("page-list")
        back()
        waitFor("detail-list")
        assertEquals(
            "The first playlist is where it was",
            place,
            placeOf("Song 135", "detail-list"),
            1f
        )
        assertEquals(
            "Its songs are not asked for again",
            asked,
            tidal.log.count { "playlists/list-1/items" in it }
        )
        back()
        waitFor("page-list")
        back()
        waitFor("home-list")
    }
}
