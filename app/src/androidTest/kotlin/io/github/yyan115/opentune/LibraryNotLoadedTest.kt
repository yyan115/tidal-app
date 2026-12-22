package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The library of an account that TIDAL does not send. Each tab and each playlist folder says why,
 * and none of them says that nothing is there until TIDAL has said so.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LibraryNotLoadedTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val tab = mutableIntStateOf(0)
    private val nothing = listOf(
        R.string.library_no_saved,
        R.string.library_no_albums,
        R.string.library_no_artists,
        R.string.playlist_none
    )

    @Before fun startWithoutACopy() {
        app.library.clearCache(tidal.userId)
        app.settings.update { it.copy(offline = false, welcomeDone = true, setupPending = false) }
    }

    @After fun clean() = app.library.clearCache(tidal.userId)

    /** The library as the model has it, loaded for the first time. */
    private fun showTheLibrary() {
        compose.setContent {
            val state by model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") {
                LibraryScreen(state, model, {}, {}, {}, tab.intValue, {})
            }
        }
        waitFor { library.read && !syncing && (library.error != null || library.known.size == 4) }
    }

    private fun waitFor(state: io.github.yyan115.opentune.ui.AppState.() -> Boolean) {
        compose.waitUntil(30_000) { model.state.value.state() }
        compose.waitForIdle()
    }

    private fun text(id: Int) = compose.activity.getString(id)
    private fun count(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size
    private fun titleBounds() =
        compose.onNodeWithTag("track-count").fetchSemanticsNode().boundsInRoot
    private fun counted(songs: Int) =
        compose.activity.resources.getQuantityString(R.plurals.track_count, songs, songs)

    // Fixes: Library showing 0 tracks while it loads
    // Fixes: Library and playlist folders shown as empty when they could not load
    @Test fun aLibraryThatDidNotLoadSaysWhyInEachTabUntilTryingAgainLoadsIt() {
        tidal.tracks.addAll(listOf(1, 2, 3))
        // Every request is refused.
        tidal.refuse = "" to 404
        showTheLibrary()
        for ((number, words) in nothing.withIndex()) {
            compose.runOnIdle { tab.intValue = number }
            compose.waitForIdle()
            assertEquals("Tab $number", 0, count(text(words)))
            compose.onNodeWithText(model.state.value.library.error!!).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
        }
        compose.runOnIdle { tab.intValue = 0 }
        compose.waitForIdle()
        assertEquals(0, count(counted(0)))
        val title = titleBounds()
        tidal.refuse = null
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        waitFor { !syncing && library.known.size == 4 }
        assertEquals("The number comes with the list", 1, count(counted(3)))
        assertEquals("The title stays where it is", title.topLeft, titleBounds().topLeft)
        assertEquals(0, count(text(R.string.action_retry)))
        for (number in 1..3) {
            compose.runOnIdle { tab.intValue = number }
            compose.waitForIdle()
            compose.onNodeWithText(text(nothing[number])).assertIsDisplayed()
        }
    }

    // Fixes: Library and playlist folders shown as empty when they could not load
    @Test fun aFolderThatDidNotLoadSaysWhyUntilTryingAgainLoadsIt() {
        tidal.folders["night"] = "Night drives"
        tab.intValue = 3
        showTheLibrary()
        tidal.refuse = "playlists/folders" to 404
        compose.onNodeWithText("Night drives").performClick()
        waitFor { "night" in library.missingFolders }
        assertEquals(0, count(text(R.string.folder_empty)))
        compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
        tidal.refuse = null
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        waitFor { "night" in folders }
        assertEquals(emptyList<Release>(), model.state.value.folders["night"])
        compose.onNodeWithText(text(R.string.folder_empty)).assertIsDisplayed()
        assertEquals(0, count(text(R.string.action_retry)))
    }
}
