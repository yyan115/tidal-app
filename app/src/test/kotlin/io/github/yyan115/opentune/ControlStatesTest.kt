package io.github.yyan115.opentune

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Buttons, rows and lists show what is true and can be used by every way of using the screen.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class ControlStatesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }
    private val model get() = stage.model

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun words(id: Int, vararg values: Any) = compose.onNodeWithText(stage.text(id, *values))

    private fun there(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun untilThere(text: String) = stage.until("\"$text\" is on the screen") { there(text) }

    private fun artistPage(path: String, bio: String) {
        stage.pages[path] = stage.page(
            """{"id":"h","type":"ARTIST_HEADER","artist":{"id":6,"name":"Artist 6"},
                "bio":{"text":"$bio","source":"TIDAL"}}"""
        )
    }

    private fun enabled(label: String): Boolean {
        val node = compose.onNodeWithText(label).fetchSemanticsNode()
        return androidx.compose.ui.semantics.SemanticsProperties.Disabled !in node.config
    }

    @Test fun followCanBeTappedSoonAfterTheFirstLoadOfAListFailed() {
        stage.artists += 6
        artistPage("pages/artist", "")
        val failed = java.util.concurrent.atomic.AtomicBoolean()
        stage.instead = { line ->
            MockResponse().setResponseCode(500).takeIf {
                "favorites/albums?limit=100" in line && failed.compareAndSet(false, true)
            }
        }
        stage.show(wait = false)
        stage.until("the load failed") {
            model.state.value.library.error != null && !model.state.value.syncing
        }
        compose.runOnIdle { model.openPage(PageRoute.artist("6", "Artist 6")) }
        val follow = stage.text(R.string.artist_follow)
        untilThere(follow)
        assertEquals("While the list is missing", false, enabled(follow))
        // Two minutes with the app on the screen.
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
            compose.waitForIdle()
        }
        val following = stage.text(R.string.artist_following)
        untilThere(following)
        assertEquals("After TIDAL answers again", true, enabled(following))
    }

    // Fixes: Follow and Save shown as not set while the library loads
    // Fixes the kind (table): Follow and Save shown as not set while the library loads
    @Test fun aHeartCanBeTappedOnceTheListIsKnown() {
        stage.artists += 6
        stage.albums += 5
        stage.playlists += "q" to "Theirs"
        artistPage("pages/artist", "")
        stage.pages["pages/album"] = stage.page(
            """{"id":"h","type":"ALBUM_HEADER","album":{"id":5,"title":"Album 5"}}"""
        )
        val held = CountDownLatch(1)
        stage.before = { if ("favorites/albums?limit=100" in it) held.await(20, TimeUnit.SECONDS) }
        stage.show(wait = false)
        val save = stage.text(R.string.playlist_save)
        val screens = listOf(
            Triple(
                { model.openPage(PageRoute.artist("6", "Artist 6")) },
                R.string.artist_follow,
                R.string.artist_following
            ),
            Triple(
                { model.openPage(PageRoute.album("5", "Album 5")) },
                R.string.album_save,
                R.string.album_saved
            )
        )
        for ((open, unset, _) in screens) {
            compose.runOnIdle {
                model.closeAll()
                open()
            }
            untilThere(stage.text(unset))
            assertEquals("Before the list is read", false, enabled(stage.text(unset)))
        }
        compose.runOnIdle {
            model.closeAll()
            model.open(Release("q", "Theirs", "", type = ReleaseType.PLAYLIST, ownerId = "1"))
        }
        stage.until("the heart of the playlist") {
            compose.onAllNodes(hasContentDescription(save)).fetchSemanticsNodes().isNotEmpty()
        }
        val heart = { compose.onNodeWithContentDescription(save).fetchSemanticsNode().config }
        assertTrue(
            "The heart of a playlist before the list is read",
            androidx.compose.ui.semantics.SemanticsProperties.Disabled in heart()
        )
        held.countDown()
        stage.until("the saved playlist") {
            there("Theirs") && !model.state.value.syncing
        }
        compose.onNodeWithContentDescription(stage.text(R.string.playlist_unsave)).performClick()
        for ((open, _, set) in screens) {
            compose.runOnIdle {
                model.closeAll()
                open()
            }
            untilThere(stage.text(set))
            assertEquals("Once the list is read", true, enabled(stage.text(set)))
        }
    }

    /** Whether the text that starts with [start] ends before its last word. */
    private fun cut(start: String): Boolean {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNode(hasText(start, substring = true)).fetchSemanticsNode()
        compose.runOnUiThread {
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        }
        return results.single().hasVisualOverflow
    }

    // Fixes: Read more missing on some artist and album texts
    // Fixes the kind (table): Read more missing on some artist and album texts
    @Test fun readMoreIsThereWhenTheTextIsCut() {
        val texts = listOf(
            "Alpha.<br><br>Born later.<br><br>Plays still.",
            "Beta " + "has a text of some words. ".repeat(7),
            "Gamma " + "has a much longer text of many words. ".repeat(12),
            "Delta has one line."
        )
        texts.forEachIndexed { number, bio -> artistPage("pages/data/$number", bio) }
        stage.show()
        val more = stage.text(R.string.text_read_more)
        var offered = 0
        texts.forEachIndexed { number, bio ->
            compose.runOnIdle {
                model.closeAll()
                model.openPage(PageRoute.path("pages/data/$number"))
            }
            val start = bio.substringBefore(' ').substringBefore('<')
            stage.until("the text") {
                compose.onAllNodes(hasText(start, substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            if (cut(start)) offered++
            assertEquals("Read more under \"$start\"", cut(start), there(more))
        }
        assertTrue("Some texts are cut and some are not", offered in 1 until texts.size)
    }

    private fun albumRow(id: Int, title: String) = """{"items":[{"id":$id,"title":"$title"}]}"""

    // Fixes: Results of an earlier search left under new words after a failed search
    // Fixes the kind (table): Results of an earlier search left under new words after a failed search
    @Test fun resultsOfOtherWordsDoNotStay() {
        stage.instead = { line ->
            MockResponse().setBody(
                """{"tracks":{"items":[${stage.song(21)}]},
                    "albums":${albumRow(2, "Abbey")}}"""
            ).takeIf { "GET search" in line && "abba" in line }
                ?: MockResponse().setResponseCode(500).takeIf { "GET search" in line }
        }
        stage.show()
        words(R.string.nav_search).performClick()
        val field = { compose.onNode(hasSetTextAction()) }
        field().performTextInput("abba")
        val tabs = listOf(
            R.string.search_tab_top to "Song 21",
            R.string.label_tracks to "Song 21",
            R.string.label_albums to "Abbey"
        )
        untilThere("Song 21")
        field().performTextClearance()
        field().performTextInput("abba")
        untilThere("Song 21")
        field().performTextClearance()
        field().performTextInput("queen")
        stage.until("the failure") { model.state.value.searchError != null }
        for ((tab, row) in tabs) {
            words(tab).performClick()
            compose.waitForIdle()
            assertEquals("A result of other words on a tab", false, there(row))
        }
    }

    /** A list that counts how often its items are read. */
    private class Counted<T>(private val items: List<T>) : AbstractList<T>() {
        var reads = 0
        override val size get() = items.size
        override fun get(index: Int): T {
            reads++
            return items[index]
        }
    }

    // Fixes: Artists and playlists sorted again at every step of a download
    // Fixes the kind (table): Artists and playlists sorted again at every step of a download
    @Test fun aStepOfADownloadSortsNoList() {
        fun releases(type: ReleaseType) =
            Counted(List(30) { Release("$it", "Name ${30 - it}", "", type = type) })
        val artists = releases(ReleaseType.ARTIST)
        val playlists = releases(ReleaseType.PLAYLIST)
        val state = mutableStateOf(
            AppState(signedIn = true, artists = artists, playlists = playlists)
        )
        val filter = mutableStateOf(2)
        compose.setContent {
            OpenTuneTheme("dark") {
                LibraryScreen(state.value, model, {}, {}, {}, filter.value) { filter.value = it }
            }
        }
        for ((tab, list) in listOf(2 to artists, 3 to playlists)) {
            filter.value = tab
            compose.waitForIdle()
            val before = list.reads
            for (step in 1..3) {
                state.value = state.value.copy(message = "$tab $step")
                compose.waitForIdle()
            }
            assertEquals("Reads of the list on tab $tab", before, list.reads)
        }
    }
}
