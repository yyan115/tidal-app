package io.github.yyan115.opentune

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An arrow after an action means that it opens a page. "View all" opens one, and "Clear" and "New
 * playlist" do not.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SectionActionsTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<*>? = null

    @After fun close() {
        scenario?.close()
    }

    private fun open(page: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario = ActivityScenario.launch<android.app.Activity>(
            Intent().setClassName(
                context.packageName,
                "io.github.yyan115.opentune.preview.ThemePreviewActivity"
            )
                .putExtra("page", page).putExtra("theme", "dark")
        )
        compose.waitForIdle()
    }

    @Test fun viewAllKeepsItsArrow() {
        open("home")
        // On a wide screen the cover of the first card fills the screen, and the sections with
        // "View all" start below it.
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty()
        }
        // The page has no TIDAL to answer it, so its rows are there once both parts have failed.
        var pages: PagesViewModel? = null
        scenario!!.onActivity {
            pages = ViewModelProvider(it as ComponentActivity)[PagesViewModel::class.java]
        }
        compose.waitUntil(20_000) {
            listOf(PageRoute.ForYou, PageRoute.Home).all { route ->
                val page = pages!!.state.value[route.key]
                page != null && !page.loading && page.error != null
            }
        }
        compose.onAllNodes(
            hasScrollToNodeAction()
        ).onFirst().performScrollToNode(hasText("View all"))
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("View all").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(
            hasTestTag("section-arrow"),
            useUnmergedTree = true
        ).assertCountEquals(compose.onAllNodesWithText("View all").fetchSemanticsNodes().size)
    }

    @Test fun newPlaylistHasNoArrow() {
        val app = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
        val songs = (1..2).map {
            io.github.yyan115.opentune.core.Track(
                "local:arrow-$it",
                "Arrow Song $it",
                "Arrow test",
                "Local",
                durationMs = 30_000,
                localUri = "content://arrow/$it"
            )
        }
        songs.forEach(app.library::save)
        app.settings.update { it.copy(welcomeDone = true, offline = false) }
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("New playlist").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("shuffle-all").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodes(
                hasTestTag("section-arrow"),
                useUnmergedTree = true
            ).assertCountEquals(0)
        } finally {
            songs.forEach { app.library.removeLocal(it.id) }
        }
    }
}
