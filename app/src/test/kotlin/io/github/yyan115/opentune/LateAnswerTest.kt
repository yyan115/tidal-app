package io.github.yyan115.opentune

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.TidalLink
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageScreen
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.Windows
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * Music that needs an answer of TIDAL plays when the answer arrives, unless the listener has
 * chosen something else in the meantime.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LateAnswerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = PageStage(total = 30, sent = 20)

    private lateinit var model: MainViewModel

    @Before fun show() {
        stage.connect()
        model = MainViewModel(stage.app)
        val pages = PagesViewModel(stage.app)
        compose.setContent {
            val state by model.state.collectAsState()
            OpenTuneTheme("dark") {
                PageScreen(PageRoute.album("1", "Long album"), state, model, pages) {}
            }
        }
        await { compose.onAllNodesWithTag("play-all").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun await(done: () -> Boolean) = compose.waitUntil(30_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        done()
    }

    /** A way to choose music, and the end of the address whose answer it waits for. */
    private class Way(val name: String, val request: String, val start: () -> Unit)

    private fun model(step: MainViewModel.() -> Unit): () -> Unit =
        { compose.runOnIdle { model.step() } }

    private fun button(tag: String): () -> Unit =
        { val _ = compose.onNodeWithTag(tag).performClick() }

    private fun ways() = listOf(
        Way("radio of a track", "/radio", model { playTrackRadio(stage.songs().first()) }),
        Way("radio of an artist", "/radio", model { playArtistRadio("1") }),
        Way("top tracks of an artist", "/toptracks", model { playArtistTopTracks("1") }),
        Way("mix", "/items", model { playMix("1") }),
        Way("spoken request", "search", model { playFromSearch("Song") }),
        Way(
            "link to a song",
            "tracks/9100001",
            model { openLink(TidalLink(TidalLink.Type.TRACK, "9100001"), Windows()) }
        ),
        Way("Play of a long list", "pages/data/rest", button("play-all")),
        Way("Shuffle of a long list", "pages/data/rest", button("shuffle-all"))
    )

    /** What the listener does while the answer is on its way, and the source that stays. */
    private fun choices(): List<Triple<String, MainViewModel.() -> Unit, String>> = listOf(
        Triple(
            "another list",
            { play(listOf(Track("2", "Later", "Artist")), 0, "chosen later") },
            "chosen later"
        ),
        Triple("stop", { stopPlayback() }, BEFORE),
        Triple("cleared queue", { clearQueue() }, BEFORE),
        Triple("song of the queue", { jumpTo(0) }, BEFORE),
        Triple("pause or play", { togglePlay() }, BEFORE)
    )

    private fun settle() {
        val work = ReflectionHelpers.getField<Any>(model, "work")
        await { ReflectionHelpers.getField<Job>(work, "jobs").children.none { it.isActive } }
    }

    /** The source of the queue after [way] got its answer, with [meanwhile] done before that. */
    private fun sourceAfter(way: Way, meanwhile: MainViewModel.() -> Unit): String {
        model { play(listOf(Track("1", "Before", "Artist")), 0, BEFORE) }()
        val asked = CountDownLatch(1)
        val held = CountDownLatch(1)
        stage.gate = { path ->
            if (path.endsWith(way.request) && asked.count > 0) {
                asked.countDown()
                val _ = held.await(30, TimeUnit.SECONDS)
            }
        }
        way.start()
        await { asked.count == 0L }
        model(meanwhile)()
        held.countDown()
        settle()
        stage.gate = {}
        return model.state.value.playback.source
    }

    @Test fun anAnswerPlaysWhenNothingElseWasChosen() {
        val silent = ways().filter { sourceAfter(it) {} == BEFORE }.map { it.name }
        assertEquals("ways that played nothing", emptyList<String>(), silent)
    }

    // Fixes: Music chosen later replaced by a radio, a mix or a list that arrived late
    // Fixes the kind (table): Music chosen later replaced by a radio, a mix or a list that arrived late
    @Test fun anAnswerThatArrivesLatePlaysNothing() {
        val replaced = ways().flatMap { way ->
            choices().filter { (_, choice, kept) -> sourceAfter(way, choice) != kept }
                .map { "${way.name} after ${it.first}" }
        }
        assertEquals("choices that a late answer replaced", emptyList<String>(), replaced)
    }

    private companion object {
        const val BEFORE = "before"
    }
}
