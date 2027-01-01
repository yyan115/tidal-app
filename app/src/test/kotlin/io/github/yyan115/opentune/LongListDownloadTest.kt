package io.github.yyan115.opentune

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * The Download button of a list that is longer than its page: the rest of the list is asked for
 * first, and the download that the listener asked for is not lost while that takes.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class LongListDownloadTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = PageStage(total = 30, sent = 20)

    private lateinit var model: MainViewModel

    @Before fun show() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext<OpenTuneApp>()
        )
        stage.connect()
        stage.app.settings.update {
            it.copy(welcomeDone = true, setupPending = false, checkUpdates = false)
        }
        model = MainViewModel(stage.app)
        // The screen takes the model of the pages from the activity. The factory that the library
        // keeps would give it the app of the first test of the run.
        val factory = ViewModelProvider.AndroidViewModelFactory(stage.app)
        val _ = ViewModelProvider(compose.activity, factory)[PagesViewModel::class.java]
        compose.setContent {
            val state by model.state.collectAsState()
            OpenTuneTheme("dark") { OpenTuneRoot(model, state) }
        }
        open("1")
    }

    /** Opens the page of the album [id] in the place of the page that is open. */
    private fun open(id: String) {
        compose.runOnIdle {
            model.closeAll()
            model.openPage(PageRoute.album(id, "Long album"))
        }
        compose.waitForIdle()
        await { compose.onAllNodesWithTag("download-all").fetchSemanticsNodes().isNotEmpty() }
    }

    /** Waits for [done] while the time of the app goes on, with the waits before another try. */
    private fun await(done: () -> Boolean) = compose.waitUntil(30_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        done()
    }

    private fun tap() {
        val _ = compose.onNodeWithTag("download-all").performClick()
    }

    /** Waits until no work for the account is left, and what it asked for is on the screen. */
    private fun settle() {
        val work = ReflectionHelpers.getField<Any>(model, "work")
        await { ReflectionHelpers.getField<Job>(work, "jobs").children.none { it.isActive } }
        compose.waitForIdle()
    }

    private fun shown(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun confirm() {
        compose.onNode(
            hasText("Download") and hasClickAction() and hasAnyAncestor(hasTestTag("app-dialog"))
        ).performClick()
        compose.waitForIdle()
        settle()
    }

    private fun asked(meanwhile: () -> Unit): Boolean {
        val held = CountDownLatch(1)
        val before = stage.restAsked
        stage.restHeld = held
        tap()
        await { stage.restAsked > before }
        meanwhile()
        compose.waitForIdle()
        held.countDown()
        settle()
        return shown("Download 30 songs?")
    }

    // Fixes: Download of a long list lost when its page was scrolled or left while it loaded
    // Fixes the kind (table): Download of a long list lost when its page was scrolled or left while it loaded
    @Test fun aDownloadIsAskedAboutWhateverBecomesOfThePageWhileTheRestLoads() {
        val meanwhile = listOf<Pair<String, () -> Unit>>(
            "scrolled" to {
                val _ = compose.onNodeWithTag("page-list").performScrollToIndex(20)
            },
            "left" to { compose.runOnIdle { model.closeDetail() } }
        )
        val downloaded = meanwhile.map { (name, step) ->
            stage.app.downloads.cancelAll()
            open(name)
            if (asked(step)) confirm()
            name to stage.app.downloads.list.waiting()
        }
        assertEquals(meanwhile.map { it.first to 30 }, downloaded)
    }

    /** The question comes over whatever the listener looks at by then. */
    @Test fun theQuestionAboutAListNamesTheList() {
        compose.runOnIdle {
            model.closeAll()
            model.openPage(PageRoute.mix("1", "Night drives"))
        }
        compose.waitForIdle()
        await { compose.onAllNodesWithTag("download-all").fetchSemanticsNodes().isNotEmpty() }
        val question = asked { compose.runOnIdle { model.closeDetail() } }
        val named = compose.onAllNodes(
            hasText("Night drives") and hasAnyAncestor(hasTestTag("app-dialog"))
        ).fetchSemanticsNodes().size
        assertEquals(true to 1, question to named)
    }

    @Test fun aSecondTapWhileTheListIsOnItsWayAsksForItOnce() {
        val question = asked { tap() }
        assertEquals(true to 1, question to stage.restAsked)
    }

    // Fixes: Part of a long list played or downloaded without a word when the rest of it was not loaded
    @Test fun aRequestThatFailsForAWhileIsSentAgain() {
        stage.restFailures = 2
        tap()
        await { stage.restAsked >= 3 }
        settle()
        assertEquals(true to 3, shown("Download 30 songs?") to stage.restAsked)
    }

    @Test fun aListThatStaysCutShortDownloadsWhatCameAndSaysSo() {
        stage.restFails = true
        tap()
        await { shown("Download 20 songs?") }
        assertEquals(true, shown("TIDAL is temporarily unavailable. Try again shortly."))
        confirm()
        assertEquals(20, stage.app.downloads.list.waiting())
    }
}
