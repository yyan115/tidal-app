package io.github.yyan115.opentune

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.CarouselModule
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The mixes of a listener, as TIDAL sends them: a row of the For You page holds the first six, with
 * the number of all of them, and the rest is asked for at once. Each mix shows its artists, as
 * TIDAL's app shows them, and not "Created by TIDAL", which every mix has.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MixesRowTest {
    @get:Rule(order = -5)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal().apply {
        pages = { path, offset ->
            when {
                path == "pages/for_you" -> page((1..minOf(mixes, 6)).toList(), total = mixes)

                path == "pages/data/mixes" && offset == 6 -> """{"limit":50,"offset":6,"totalNumberOfItems":$mixes,"items":[${(7..mixes).joinToString(
                    ",",
                    transform = ::mix
                )}]}"""

                else -> null
            }
        }
    }

    @get:Rule val screen = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val pages get() = ViewModelProvider(screen.activity)[PagesViewModel::class.java]

    /** How many mixes the listener has. */
    @Volatile private var mixes = 8

    private fun mix(n: Int) =
        """{"id":"mix$n","title":"My Mix $n","subTitle":"Artist $n, Artist ${n + 10} and more","shortSubtitle":"Created by TIDAL","mixType":"DAILY_MIX"}"""

    private fun page(mixes: List<Int>, total: Int) =
        """{"title":"For you","rows":[{"modules":[{"id":"mixes","type":"MIX_LIST","title":"Custom mixes",
        "pagedList":{"dataApiPath":"pages/data/mixes","limit":6,"offset":0,"totalNumberOfItems":$total,"items":[${mixes.joinToString(
            ",",
            transform = ::mix
        )}]}}]}]}"""

    /**
     * The row of the Home screen itself, as the listener sees it: it is moved to each mix, and its
     * card shows with its name and its artists.
     */
    @Test fun theRowOnHomeShowsEachOfTheEightMixes() = everyCardShows(8)

    @Test fun theRowOnHomeShowsEveryMixWhateverTheirNumber() {
        for (count in listOf(1, 5, 6, 7, 12)) everyCardShows(count)
    }

    private fun everyCardShows(count: Int) {
        mixes = count
        screen.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        }
        // Home loads the page by itself when it opens, and a load that runs is not started again.
        // The page with this number of mixes is asked for after it.
        screen.waitUntil(20_000) { pages.state.value[PageRoute.ForYou.key]?.loading == false }
        screen.runOnIdle { pages.load(PageRoute.ForYou, force = true) }
        screen.waitUntil(20_000) {
            (
                pages.state.value[PageRoute.ForYou.key]?.page?.modules
                    ?.singleOrNull() as? CarouselModule
                )?.items?.size == count
        }
        val home = androidx.compose.ui.test.hasTestTag("home-list")
        val row = androidx.compose.ui.test.hasScrollToIndexAction() and
            androidx.compose.ui.test.hasAnyChild(
                androidx.compose.ui.test.hasText("My Mix", substring = true)
            )
        screen.waitUntil(10_000) { screen.onAllNodes(home).fetchSemanticsNodes().isNotEmpty() }
        // The page arrives in the view model first, and the list of the screen gets its rows with
        // the next frames.
        screen.waitUntil(10_000) {
            screen.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() ||
                runCatching { screen.onNode(home).performScrollToNode(row) }.isSuccess
        }
        for (n in 1..count) {
            screen.onNode(row).performScrollToNode(androidx.compose.ui.test.hasText("My Mix $n"))
            screen.onNode(androidx.compose.ui.test.hasText("My Mix $n")).assertIsDisplayed()
            assertEquals(
                "$count mixes: the artists of mix $n",
                1,
                screen.onAllNodesWithText(
                    "Artist $n, Artist ${n + 10} and more"
                ).fetchSemanticsNodes().size
            )
        }
    }

    @Test fun everyMixOfTheListenerShowsWithItsArtists() {
        screen.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
            pages.load(PageRoute.ForYou, force = true)
        }
        screen.waitUntil(20_000) {
            (
                pages.state.value[PageRoute.ForYou.key]?.page?.modules
                    ?.singleOrNull() as? CarouselModule
                )?.items?.size == 8
        }
        val row =
            pages.state.value[PageRoute.ForYou.key]!!.page!!.modules.single() as CarouselModule
        assertEquals((1..8).map { "My Mix $it" }, row.items.map { it.title })
        screen.waitUntil(10_000) {
            screen.onAllNodesWithText(
                "Artist 1, Artist 11 and more",
                substring = true
            ).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            "No mix says Created by TIDAL",
            0,
            screen.onAllNodesWithText("Created by TIDAL").fetchSemanticsNodes().size
        )
    }
}
