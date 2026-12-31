package io.github.yyan115.opentune

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.ui.ListDownloadQuestion
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageScreen
import io.github.yyan115.opentune.ui.PagesViewModel
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
 * A list of more songs than its page holds, as TIDAL sends a long one. The page has the first 20,
 * and the others are asked for when the listener plays or downloads the list.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PartialAlbumTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = PageStage(total = 30, sent = 20)

    private lateinit var model: MainViewModel

    private var open by mutableStateOf(true)

    private var route by mutableStateOf(PageRoute.album("1", "Long album"))

    @Before fun show() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext<OpenTuneApp>()
        )
        stage.connect()
        model = MainViewModel(stage.app)
        val pages = PagesViewModel(stage.app)
        compose.setContent {
            val state by model.state.collectAsState()
            OpenTuneTheme("dark") {
                if (open) PageScreen(route, state, model, pages) {}
                ListDownloadQuestion(state, model)
            }
        }
        // The test has no player service, and the app says so once.
        await { model.state.value.message != null }
        compose.runOnIdle { model.messageShown() }
    }

    /** Waits for [done] while the time of the app goes on, with the waits before another try. */
    private fun await(done: () -> Boolean) = compose.waitUntil(30_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        done()
    }

    private fun awaitPage() =
        await { compose.onAllNodesWithTag("download-all").fetchSemanticsNodes().isNotEmpty() }

    /** Waits until no work for the account is left, and what it asked for is on the screen. */
    private fun settle() {
        val work = ReflectionHelpers.getField<Any>(model, "work")
        await { ReflectionHelpers.getField<Job>(work, "jobs").children.none { it.isActive } }
        compose.waitForIdle()
    }

    private fun asked() = compose.onAllNodes(hasText("songs?", substring = true))
        .fetchSemanticsNodes().size

    /** Taps Download on the page, and confirms the question when one is asked. */
    private fun download() {
        awaitPage()
        compose.onNodeWithTag("download-all").performClick()
        await {
            asked() > 0 || stage.app.downloads.list.waiting() > 0 ||
                model.state.value.message != null
        }
        if (asked() > 0) {
            compose.onNode(hasText("Download") and hasClickAction()).performClick()
        }
        settle()
    }

    /** Downloads a list of [total] songs, and returns how many songs are queued then. */
    private fun queuedOf(total: Int, fails: Boolean): Int {
        stage.app.downloads.cancelAll()
        compose.runOnIdle { model.messageShown() }
        stage.total = total
        stage.restFails = fails
        compose.runOnIdle { route = PageRoute.album("$total") }
        compose.waitForIdle()
        settle()
        download()
        return stage.app.downloads.list.waiting()
    }

    // Fixes: Part of a long list played or downloaded without a word when the rest of it was not loaded
    // Fixes the kind (table): Part of a long list played or downloaded without a word when the rest of it was not loaded
    @Test fun aDownloadTakesEverySongOfAListOrWhatCameAndSaysSo() {
        // Each list is longer than its page: one whose rest fails, and one that is longer than the
        // list that Play takes.
        val lists = listOf(Triple(30, true, 20), Triple(600, false, 600))
        assertEquals(
            lists.map { it.first to it.third },
            lists.map { (total, fails, _) -> total to queuedOf(total, fails) }
        )
    }

    @Test fun aDownloadStopsAtTenThousandSongs() {
        assertEquals(10_000, queuedOf(10_001, false))
    }

    @Test fun aListThatCouldNotBeLoadedSaysWhy() {
        stage.restFails = true
        awaitPage()
        compose.onNodeWithTag("download-all").performClick()
        await { asked() > 0 }
        compose.onNodeWithText("TIDAL is temporarily unavailable. Try again shortly.")
            .assertExists()
    }

    // Fixes: Part of a long list played or downloaded without a word when the rest of it was not loaded
    @Test fun playOfAListThatStaysCutShortPlaysWhatCameAndSaysSo() {
        val said = mutableListOf<String?>()
        val watch = CoroutineScope(Dispatchers.Unconfined)
            .launch { model.state.collect { said += it.message } }
        awaitPage()
        stage.restFails = true
        compose.onNodeWithTag("play-all").performClick()
        await { model.state.value.playback.source == "Long album" }
        watch.cancel()
        assertEquals(
            "the reason is said, and the rest was asked for once more",
            true to 2,
            ("TIDAL is temporarily unavailable. Try again shortly." in said) to stage.restAsked
        )
    }

    // Fixes: Play and Shuffle of a long album lost when its page was left while it loaded
    // Fixes the kind (table): Play and Shuffle of a long album lost when its page was left while it loaded
    @Test fun playAndShuffleGoOnWhenThePageIsLeftWhileTheRestLoads() {
        val played = listOf("play-all", "shuffle-all").map { button ->
            // The source of the queue is the name of the page that was played.
            compose.runOnIdle {
                route = PageRoute.album(button, button)
                open = true
            }
            compose.waitForIdle()
            awaitPage()
            val held = CountDownLatch(1)
            stage.restHeld = held
            val before = stage.restAsked
            compose.onNodeWithTag(button).performClick()
            await { stage.restAsked > before }
            compose.runOnIdle { open = false }
            compose.waitForIdle()
            held.countDown()
            settle()
            button to model.state.value.playback.source
        }
        assertEquals(listOf("play-all" to "play-all", "shuffle-all" to "shuffle-all"), played)
    }

    @Test fun aNewerChoiceAndAStopTakeThePlaceOfAListOnItsWay() {
        val sources = listOf("chosen", "stopped").map { then ->
            compose.runOnIdle {
                route = PageRoute.album(then, then)
                open = true
            }
            compose.waitForIdle()
            awaitPage()
            val held = CountDownLatch(1)
            stage.restHeld = held
            val before = stage.restAsked
            compose.onNodeWithTag("play-all").performClick()
            await { stage.restAsked > before }
            compose.runOnIdle {
                if (then == "chosen") {
                    model.play(stage.songs().take(1), 0, "chosen later")
                } else {
                    model.stopPlayback()
                }
            }
            held.countDown()
            settle()
            model.state.value.playback.source
        }
        // A list that arrives late would put the name of its page in place of the newer choice.
        assertEquals(listOf("chosen later", "chosen later"), sources)
    }
}
