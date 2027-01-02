package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageUi
import io.github.yyan115.opentune.ui.PagesViewModel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A list that the listener looks at keeps what they loaded, and shows what TIDAL holds when they
 * ask for it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class StalePagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }
    private val model get() = stage.model

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun words(id: Int, vararg values: Any) = compose.onNodeWithText(stage.text(id, *values))

    private fun there(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun untilThere(text: String) = stage.until("\"$text\" is on the screen") { there(text) }

    /** Five minutes and more go by since each page was loaded. */
    private fun minutesPass() {
        val field = PagesViewModel::class.java.getDeclaredField("mutable")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val pages = field.get(stage.pageModel) as MutableStateFlow<Map<String, PageUi>>
        pages.update { all -> all.mapValues { it.value.copy(loadedAt = 1) } }
    }

    private fun loadMore() {
        val button = stage.text(R.string.action_load_more)
        compose.onNodeWithTag("page-list").performScrollToNode(hasText(button))
        compose.onNodeWithText(button).performClick()
    }

    /** Whether the list of the page has the row [text], wherever it is scrolled to. */
    private fun has(text: String): Boolean = try {
        compose.onNodeWithTag("page-list").performScrollToNode(hasText(text))
        true
    } catch (_: AssertionError) {
        false
    }

    private fun pull(list: String) {
        compose.onNodeWithTag(list).performTouchInput { swipeDown() }
        compose.waitForIdle()
    }

    /** A page with a list of nine songs, of which TIDAL gives three at a time. */
    private fun hits(more: CountDownLatch = CountDownLatch(0)) {
        stage.pages["pages/data/hits"] = stage.page(stage.trackList(3, 9))
        stage.before = { if ("data/more" in it) more.await(20, TimeUnit.SECONDS) }
        stage.instead = { line ->
            Regex("data/more\\?.*offset=(\\d+)").find(line)?.let { found ->
                val first = found.groupValues[1].toInt()
                val items = (first + 1..first + 3).joinToString(",") { stage.song(it) }
                MockResponse().setBody("""{"items":[$items]}""")
            }
        }
        stage.show()
        compose.runOnIdle { model.openPage(PageRoute.path("pages/data/hits", "Hits")) }
        untilThere("Song 3")
    }

    // Fixes: Rows added with Load more lost after coming back to a page
    // Fixes the kind (table): Rows added with Load more lost after coming back to a page
    @Test fun addedRowsStayWhenThePageComesBack() {
        hits()
        loadMore()
        stage.until("the rows") { has("Song 6") }
        loadMore()
        stage.until("the rows") { has("Song 9") }
        // Back from another page and from the settings, after some minutes.
        val ways = listOf<Pair<() -> Unit, () -> Unit>>(
            { model.openPage(PageRoute.path("pages/data/next")) } to { model.closeDetail() },
            {
                model.open(Release("1", "Album", "", type = ReleaseType.ALBUM))
            } to { model.closeDetail() }
        )
        for ((leave, back) in ways) {
            compose.runOnIdle { leave() }
            compose.waitForIdle()
            minutesPass()
            compose.runOnIdle { back() }
            compose.waitForIdle()
            assertEquals("The rows that were loaded", true, has("Song 9"))
        }
    }

    @Test fun aListThatWasClosedShowsWhatTidalHoldsWhenItIsOpenedLater() {
        hits()
        loadMore()
        stage.until("the rows") { has("Song 6") }
        compose.runOnIdle { model.closeDetail() }
        compose.waitForIdle()
        minutesPass()
        // TIDAL has another first song by now.
        stage.pages["pages/data/hits"] =
            stage.page(stage.trackList(3, 9).replace("Song 1", "New song"))
        compose.runOnIdle { model.openPage(PageRoute.path("pages/data/hits", "Hits")) }
        untilThere("New song")
    }

    // Fixes the kind (table): Rows added with Load more lost after coming back to a page
    @Test fun rowsOfAnOlderPageAreNotPutOnANewOne() {
        val more = CountDownLatch(1)
        hits()
        loadMore()
        stage.until("the rows") { has("Song 6") }
        stage.before = { if ("data/more" in it) more.await(20, TimeUnit.SECONDS) }
        loadMore()
        stage.until("the request") { stage.asked("offset=6") > 0 }
        val loaded = stage.asked("GET pages/data/hits")
        // The pull loads the page again while the rows are on their way.
        compose.onNodeWithTag("page-list").performScrollToNode(hasText("Song 1"))
        pull("page-list")
        stage.until("the page again") {
            stage.asked("GET pages/data/hits") > loaded &&
                stage.pageModel.state.value.values.none { it.loading }
        }
        more.countDown()
        stage.until("the rows are read") {
            stage.app.http.dispatcher.runningCallsCount() == 0
        }
        compose.waitForIdle()
        assertEquals("Rows without the ones before them", false, has("Song 7"))
        loadMore()
        stage.until("the next rows") { has("Song 4") }
    }

    private val top = TidalClient.ROOT_FOLDER

    // Fixes: Pull down in a playlist folder not refreshing it
    // Fixes the kind (table): Pull down in a playlist folder not refreshing it
    @Test fun everyWayOfRefreshingLoadsTheOpenFolder() {
        stage.folders[top] = listOf(stage.folderRow("f", "Folder"))
        stage.folders["f"] = listOf(stage.playlistRow("p0", "First"))
        stage.show()
        words(R.string.nav_library).performClick()
        words(R.string.label_playlists).performClick()
        untilThere("Folder")
        compose.onNodeWithText("Folder").performClick()
        untilThere("First")
        val label = stage.text(R.string.library_refresh)
        val action = SemanticsMatcher("the refresh of a screen reader") { node ->
            node.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true
        }
        val ways = listOf(
            "a pull" to { pull("library-list") },
            "the action of a screen reader" to {
                val node = compose.onNode(action).fetchSemanticsNode()
                val _ = compose.runOnIdle {
                    node.config[SemanticsActions.CustomActions].first { it.label == label }.action()
                }
            },
            "the return of the connection" to { stage.connectionReturns() }
        )
        for ((number, way) in ways.withIndex()) {
            val (name, refresh) = way
            stage.folders["f"] = stage.folders.getValue("f") +
                stage.playlistRow("p${number + 1}", "Added ${number + 1}")
            // The library changed elsewhere, so that the return of the connection loads it.
            stage.albums.add(number)
            stage.until("no load runs") { !model.state.value.syncing }
            refresh()
            stage.until("after $name the folder shows the new playlist") {
                there("Added ${number + 1}")
            }
        }
    }

    private fun songs(vararg ids: Int) = CopyOnWriteArrayList(ids.toList())

    // Fixes: Playlist changed elsewhere staying out of date after a refused edit
    // Fixes the kind (table): Playlist changed elsewhere staying out of date after a refused edit
    @Test fun aRefusedChangeShowsThePlaylistAsTidalHoldsIt() {
        val mine = Release("mine", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9")
        stage.playlists += "mine" to "Mine"
        stage.instead = { line ->
            MockResponse().setResponseCode(412)
                .takeIf { "playlists/mine" in line && !line.startsWith("GET") }
        }
        stage.songs["mine"] = songs(1, 2)
        stage.show()
        val changes = mapOf<String, () -> Unit>(
            "a removal" to {
                compose.onNodeWithContentDescription(
                    stage.text(R.string.track_options, "Song 1")
                ).performClick()
                words(R.string.track_remove_from_playlist).performClick()
            },
            "a move" to {
                val _ = compose.runOnIdle { model.moveInPlaylist(mine, 0, 1) }
            },
            "a new song" to {
                val _ = compose.runOnIdle {
                    model.addToPlaylist(mine, Track("3", "Song 3", "Someone"))
                }
            },
            "a new name" to {
                val _ = compose.runOnIdle { model.renamePlaylist(mine, "Yours") }
            }
        )
        for ((name, change) in changes) {
            stage.songs["mine"] = songs(1, 2)
            compose.runOnIdle {
                model.closeAll()
                model.open(mine)
            }
            untilThere("Song 2")
            // Another device puts another song first.
            stage.songs["mine"] = songs(7, 1, 2)
            change()
            stage.until("after $name the songs of TIDAL show") { there("Song 7") }
            compose.runOnIdle { model.messageShown() }
        }
    }
}
