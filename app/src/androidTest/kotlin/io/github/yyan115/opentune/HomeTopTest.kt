package io.github.yyan115.opentune

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Home opens at its top. At a start of the app Home shows that its rows load, the played tracks are read in the meantime, and the card of the
 * last track comes above the row that shows. The card then stays in view as the first thing of Home, also after the rows have come.
 */
// Fixes: Continue listening card hidden above the top of Home after the app opens
@UnstableApi
@RunWith(AndroidJUnit4::class)
class HomeTopTest {
    // More rows than one screen holds, as on Home of a listener, so that the list can be out of its top.
    private val page = """{"title":"For you","rows":[${(1..14).joinToString(",") { row ->
        """{"modules":[{"id":"row$row","type":"MIX_LIST","title":"Row $row","pagedList":{"limit":6,"offset":0,"totalNumberOfItems":2,"items":[
        {"id":"m$row-1","title":"Mix $row 1","subTitle":"Artist"},{"id":"m$row-2","title":"Mix $row 2","subTitle":"Artist"}]}}]}"""
    }}]}"""
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OpenTuneApp
    // The page of TIDAL takes a while, so that Home shows that it loads when the card of the last track comes.
    private val tidal = FakeTidal().apply { pages = { path, _ -> if (path == "pages/for_you") page else null }; slow = "pages/for_you" to 4_000L }

    private val opened = TestRule { base, _ -> object : org.junit.runners.model.Statement() {
        override fun evaluate() {
            app.settings.update { it.copy(welcomeDone = true, setupPending = false, offline = false) }
            // Nothing has played yet, so that the card comes only with the track that the test plays.
            app.library.clearHistory()
            // The rows of an earlier start are in the cache, so Home shows them at once, as it does at every start after the first.
            app.library.cache(tidal.userId, "page:${PageRoute.ForYou.key}", page)
            base.evaluate()
        }
    } }
    private val screen = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer()).around(LibraryCleanup()).around(tidal).around(opened).around(screen)
    private val pages get() = ViewModelProvider(screen.activity)[PagesViewModel::class.java]

    @Test fun homeOpensAtTheCardOfTheLastTrack() {
        // The rows from the cache show, and TIDAL has not answered yet.
        screen.waitUntil(20_000) { pages.state.value[PageRoute.ForYou.key]?.page != null && tidal.waiting.get() > 0 }
        screen.waitForIdle()
        // The played tracks are read after the rows show.
        app.library.played(Track("8800801", "Last Song", "Last Artist", durationMs = 180_000))
        screen.waitUntil(30_000) { tidal.waiting.get() == 0 }
        screen.waitForIdle()
        assertTrueWithin("The card of the last track is in view") { screen.onAllNodesWithTag("continue-cover").fetchSemanticsNodes().isNotEmpty() }
        screen.onNodeWithTag("continue-cover").assertIsDisplayed()
    }

    private fun assertTrueWithin(message: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) { if (System.currentTimeMillis() > end) throw AssertionError(message); Thread.sleep(100) }
    }
}
