package io.github.yyan115.opentune

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
 * Home opens at its top. Its parts come one after another at a start of the app: the rows of the page of the listener and of the general page of
 * TIDAL, each from the cache or from TIDAL, and the card of the last track once the played tracks are read. Each part that comes above the rows
 * in view stays in view as the top of Home.
 */
// Fixes: Home opening below its top, past the Continue listening card or its first rows
@UnstableApi
@RunWith(AndroidJUnit4::class)
class HomeTopTest {
    // More rows than one screen holds, as on Home of a listener, so that the list can be out of its top.
    private fun page(title: String, name: String) =
        """{"title":"$title","rows":[${(1..14).joinToString(",") { row ->
            """{"modules":[{"id":"$name$row","type":"MIX_LIST","title":"$name row $row","pagedList":{"limit":6,"offset":0,"totalNumberOfItems":2,"items":[
        {"id":"$name$row-1","title":"$name mix $row 1","subTitle":"Artist"},{"id":"$name$row-2","title":"$name mix $row 2","subTitle":"Artist"}]}}]}"""
        }}]}"""
    private val forYou = page("For you", "Personal")
    private val general = page("Home", "General")
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    // The page of the listener takes a while, so that Home shows the other parts before it comes.
    private val tidal = FakeTidal().apply {
        pages =
            { path, _ -> mapOf("pages/for_you" to forYou, "pages/home" to general)[path] }
        slow =
            "pages/for_you" to 4_000L
    }

    private val opened =
        TestRule { base, description ->
            object : org.junit.runners.model.Statement() {
                override fun evaluate() {
                    app.settings.update {
                        it.copy(welcomeDone = true, setupPending = false, offline = false)
                    }
                    // Nothing has played yet, so that the card comes only with the track that the test plays.
                    app.library.clearHistory()
                    // The rows of an earlier start are in the cache, so Home shows them at once, as it does at every start after the first. The cache
                    // can hold the general page and not the page of the listener, whose rows then come above the general ones.
                    app.library.clearCache(tidal.userId)
                    if (description.methodName ==
                        "homeOpensAtTheFirstRowOfThePageOfTheListener"
                    ) {
                        app.library.cache(tidal.userId, "page:${PageRoute.Home.key}", general)
                    } else {
                        app.library.cache(tidal.userId, "page:${PageRoute.ForYou.key}", forYou)
                    }
                    base.evaluate()
                }
            }
        }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(
        EmptyPlayer()
    ).around(LibraryCleanup()).around(tidal).around(opened).around(screen)
    private val pages get() = ViewModelProvider(screen.activity)[PagesViewModel::class.java]

    @Test fun homeOpensAtTheCardOfTheLastTrack() {
        // The rows from the cache show, and TIDAL has not answered yet.
        screen.waitUntil(20_000) {
            pages.state.value[PageRoute.ForYou.key]?.page != null &&
                tidal.waiting.get() > 0
        }
        screen.waitForIdle()
        // The played tracks are read after the rows show.
        app.library.played(Track("8800801", "Last Song", "Last Artist", durationMs = 180_000))
        screen.waitUntil(30_000) { tidal.waiting.get() == 0 }
        screen.waitForIdle()
        assertTrueWithin("The card of the last track is in view") {
            screen.onAllNodesWithTag("continue-cover").fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithTag("continue-cover").assertIsDisplayed()
    }

    @Test fun homeOpensAtTheFirstRowOfThePageOfTheListener() {
        // The general rows from the cache show, and the page of the listener has not come yet.
        screen.waitUntil(20_000) {
            pages.state.value[PageRoute.Home.key]?.page != null &&
                tidal.waiting.get() > 0
        }
        screen.waitForIdle()
        screen.waitUntil(30_000) { pages.state.value[PageRoute.ForYou.key]?.page != null }
        screen.waitForIdle()
        assertTrueWithin("The first row of the listener is in view") {
            screen.onAllNodesWithText("Personal mix 1 1").fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithText("Personal mix 1 1").assertIsDisplayed()
    }

    private fun assertTrueWithin(message: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() >
                end
            ) {
                throw AssertionError(message)
            }
            Thread.sleep(100)
        }
    }
}
