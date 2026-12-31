package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.PageRoute
import java.util.concurrent.CopyOnWriteArrayList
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
 * What the listener gets when a page or a list of TIDAL does not load.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class FailedLoadsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }
    private val model get() = stage.model

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun words(id: Int, vararg values: Any) = compose.onNodeWithText(stage.text(id, *values))

    private fun there(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun untilThere(text: String) = stage.until("\"$text\" is on the screen") { there(text) }

    private val hits = PageRoute.path("pages/data/hits", "Hits")

    private fun openHits() {
        compose.runOnIdle {
            model.closeAll()
            model.openPage(hits)
        }
        untilThere("Song 3")
    }

    private fun press(text: String, list: String = "page-list") {
        compose.onNodeWithTag(list).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performClick()
    }

    private fun pull(list: String) = compose.onNodeWithTag(list)
        .performTouchInput { swipeDown(durationMillis = 1_000) }

    private fun mix() {
        stage.pages["pages/mix"] = stage.page(
            """{"id":"head","type":"MIX_HEADER","mix":{"id":"m","title":"Mix"}}""",
            stage.trackList(3, 9)
        )
    }

    // Fixes: No message when a refresh or Load more fails
    // Fixes the kind (table): No message when a refresh or Load more fails
    @Test fun whatTheListenerAsksForAndDoesNotGetIsSaid() {
        stage.pages["pages/data/hits"] = stage.page(stage.trackList(3, 9))
        stage.pages["pages/for_you"] = stage.page(stage.trackList(3, 3))
        stage.pages["pages/home"] = stage.page()
        mix()
        stage.show()
        val asks = mapOf<String, Pair<() -> Unit, () -> Unit>>(
            "a pull on Home" to Pair(
                { untilThere("Song 3") },
                { val _ = pull("home-list") }
            ),
            "a pull on a page" to Pair({ openHits() }, { val _ = pull("page-list") }),
            "Load more" to Pair(
                { openHits() },
                { press(stage.text(R.string.action_load_more)) }
            ),
            "Play on a mix" to Pair(
                {
                    compose.runOnIdle {
                        model.closeAll()
                        model.openPage(PageRoute.mix("m", "Mix"))
                    }
                    untilThere("Mix")
                },
                { press(stage.text(R.string.action_play)) }
            )
        )
        for ((name, ask) in asks) {
            val (arrive, act) = ask
            stage.lost = false
            arrive()
            stage.until("$name: no load runs") {
                !model.state.value.syncing &&
                    stage.pageModel.state.value.values.none { it.loading }
            }
            compose.runOnIdle { model.messageShown() }
            stage.lost = true
            act()
            stage.until("$name says that it failed") {
                there(stage.text(R.string.page_error_unreachable))
            }
            compose.runOnIdle { model.messageShown() }
        }
    }

    // Fixes: Retry offered in offline mode where it cannot help
    // Fixes the kind (table): Retry offered in offline mode where it cannot help
    @Test fun offlineModeOffersNoRetry() {
        stage.pages["pages/data/hits"] = stage.page(stage.trackList(3, 3))
        stage.playlists += "mine" to "Mine"
        stage.show()
        compose.runOnIdle { model.settings { it.copy(offline = true) } }
        val screens = mapOf<String, () -> Unit>(
            "a page of TIDAL" to { model.openPage(hits) },
            "a playlist" to {
                model.open(Release("mine", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9"))
            }
        )
        for ((name, open) in screens) {
            compose.runOnIdle {
                model.closeAll()
                open()
            }
            untilThere(stage.text(R.string.page_error_offline))
            compose.waitForIdle()
            assertEquals(name, false, there(stage.text(R.string.action_retry)))
        }
        // The page loads once offline mode ends.
        compose.runOnIdle {
            model.closeAll()
            model.openPage(hits)
            model.settings { it.copy(offline = false) }
        }
        untilThere("Song 3")
    }
}
