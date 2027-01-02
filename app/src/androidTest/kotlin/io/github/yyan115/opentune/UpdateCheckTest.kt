package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.SeenServers.Way
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app asks GitHub for a new release once at its start, and only when the listener allows it.
 * GitHub is the one of [StandIns].
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class UpdateCheckTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val emptyPlayer = EmptyPlayer()

    @get:Rule val compose = createEmptyComposeRule()

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val question =
        "${StandIns.GITHUB}/repos/yyan115/tidal-app/releases?per_page=10"

    @Before fun leaveTheFirstScreens() {
        app.settings.update {
            it.copy(
                welcomeDone = true,
                setupPending = false,
                offline = false,
                checkUpdates = true
            )
        }
    }

    private fun questions() = StandIns.servers.requests.filter { StandIns.GITHUB in it }

    private fun open(check: (MainViewModel) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: MainViewModel
            scenario.onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitForIdle()
            check(model)
        }
    }

    // A question holds a thread until its answer is read, which reaches the main thread after it.
    private fun settle() {
        assertTrue("The app still works", AppThreads.awaitFree(20_000))
        compose.waitForIdle()
    }

    @Test fun gitHubIsAskedOnceAndOnlyWhenTheListenerAllowsIt() {
        app.settings.update { it.copy(checkUpdates = false) }
        open { model ->
            settle()
            assertEquals("The check is off", emptyList<String>(), questions())
            app.settings.update { it.copy(checkUpdates = true, offline = true) }
            compose.waitForIdle()
            settle()
            assertEquals("Offline mode is on", emptyList<String>(), questions())
            app.settings.update { it.copy(offline = false) }
            compose.waitUntil(10_000) { questions().isNotEmpty() }
            // A change of a setting brings the app to the same place again.
            app.settings.update { it.copy(theme = "dark") }
            compose.waitUntil(10_000) { model.state.value.settings.theme == "dark" }
            settle()
            assertEquals(listOf(question), questions())
            assertNull("The version of the app is the newest", model.state.value.questions.update)
        }
    }

    @Test fun aNewerReleaseIsOfferedAndItsPageOpensInTheBrowser() {
        StandIns.servers.answers = { host, _ ->
            StandIns.releases("0.0.1", "99.1.0").takeIf { host == StandIns.GITHUB }
        }
        open { model ->
            val offer = app.getString(R.string.update_text, "99.1.0")
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(offer).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.update_download)).performClick()
            compose.waitUntil(10_000) { model.state.value.questions.update == null }
            val pages = DeviceChecks.servers.take().filter { it.way == Way.PAGE }
            assertEquals(listOf("github.com"), pages.map { it.host })
        }
    }
}
