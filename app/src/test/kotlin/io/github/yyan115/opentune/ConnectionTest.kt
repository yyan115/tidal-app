package io.github.yyan115.opentune

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.PageRoute
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a connection that is lost and comes back does to the screens, and what the app reads while
 * nobody looks.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class ConnectionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }
    private val model get() = stage.model

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun words(id: Int, vararg values: Any) = compose.onNodeWithText(stage.text(id, *values))

    private fun there(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun untilThere(text: String) = stage.until("\"$text\" is on the screen") { there(text) }

    /** Loads of the whole list of saved albums. */
    private fun loads() = stage.asked("favorites/albums?limit=100")

    /**
     * Lets [time] pass and the app do what it has to do, until it has been quiet for a while. Only
     * the main thread is run: a screen that is away draws nothing, so waiting for it to draw takes
     * seconds.
     */
    private fun settle(time: Duration = Duration.ofMillis(400)) {
        var turns = 0
        var calm = 0
        while (calm < CALM_TURNS) {
            check(turns++ < MOST_TURNS) { "The app stays busy: ${stage.requests.takeLast(6)}" }
            shadowOf(Looper.getMainLooper()).idleFor(time.dividedBy(CALM_TURNS.toLong()))
            Thread.sleep(3)
            val busy = model.state.value.syncing ||
                stage.app.http.dispatcher.runningCallsCount() > 0
            calm = if (busy) 0 else calm + 1
        }
    }

    private fun away() {
        val _ = compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    }

    private fun back() {
        val _ = compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    private val hits = PageRoute.path("pages/data/hits", "Hits")

    private fun search(words: String) {
        compose.onNodeWithText(stage.text(R.string.nav_search)).performClick()
        compose.onNode(hasSetTextAction()).performTextInput(words)
    }

    // Fixes: Error card staying after the connection returns
    // Fixes the kind (table): Error card staying after the connection returns
    @Test fun whatDidNotLoadLoadsWhenTheConnectionReturns() {
        stage.pages["pages/data/hits"] = stage.page(stage.trackList(3, 3))
        stage.playlists += "mine" to "Mine"
        stage.songs["mine"] = CopyOnWriteArrayList(listOf(11))
        stage.instead = { line ->
            MockResponse().setBody("""{"tracks":{"items":[${stage.song(21)}]}}""")
                .takeIf { line.startsWith("GET search") }
        }
        stage.show()
        val screens = mapOf<String, Pair<() -> Unit, String>>(
            "a page of TIDAL" to Pair(
                { compose.runOnIdle { model.openPage(hits) } },
                "Song 3"
            ),
            "a playlist" to Pair(
                {
                    compose.runOnIdle {
                        model.closeAll()
                        model.open(
                            Release("mine", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9")
                        )
                    }
                },
                "Song 11"
            ),
            "the search" to Pair(
                {
                    compose.runOnIdle { model.closeAll() }
                    search("song")
                },
                "Song 21"
            )
        )
        for ((name, screen) in screens) {
            val (open, song) = screen
            stage.lost = true
            open()
            stage.until("$name says that it did not load") {
                there(stage.text(R.string.action_retry))
            }
            stage.connectionReturns()
            stage.until("$name loads when the connection returns") { there(song) }
        }
    }

    // Fixes: Whole library loaded again at every change of network
    // Fixes the kind (table): Whole library loaded again at every change of network
    @Test fun aChangeOfNetworkLoadsOnlyWhatChanged() {
        stage.albums += 1
        stage.show()
        settle()
        val first = loads()
        for (turn in 1..3) stage.connectionReturns()
        settle()
        assertEquals("Nothing changed", first, loads())
        away()
        stage.albums += 2
        stage.connectionReturns()
        settle()
        assertEquals("Nobody looks", first, loads())
        back()
        stage.until("the change shows on the return") { model.state.value.albums.size == 2 }
        settle()
        // A song that was saved without a connection is sent when it returns.
        stage.lost = true
        compose.runOnIdle { val _ = model.favorite(Track("5", "Song 5", "Someone")) }
        stage.until("the failure") { model.state.value.message != null }
        stage.connectionReturns()
        stage.until("the saved song arrives at TIDAL") { 5 in stage.saved }
    }

    // Fixes: Library read again and again while the app is in the background
    // Fixes the kind (table): Library read again and again while the app is in the background
    @Test fun theLibraryIsNotReadWhileNobodyLooks() {
        stage.show()
        settle()
        val song = Track("8", "Song 8", "Someone", localUri = "file:///eight.flac")
        val changes = mapOf(
            "a finished download" to Pair(
                { stage.app.library.save(song) },
                { model.state.value.local.size }
            ),
            "a song that starts" to Pair(
                { stage.app.library.played(song) },
                { model.state.value.recent.size }
            )
        )
        away()
        for ((change, _) in changes.values) change()
        // Longer than the longest wait between two readings.
        settle(Duration.ofSeconds(20))
        for ((name, change) in changes) assertEquals("$name is read", 0, change.second())
        back()
        stage.until("the lists are read on the return") {
            changes.values.all { it.second() > 0 }
        }
    }

    private companion object {
        const val CALM_TURNS = 40
        const val MOST_TURNS = 5_000
    }
}
