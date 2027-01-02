package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AddSongsSheet
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OnDeviceScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SearchScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Search tab, the Library, the On device page and the sheet for adding songs show the same
 * search field. It has the search key on the keyboard, the same height, and a button with one name
 * that clears the text. Only the placeholder differs.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SearchFieldTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Inside the rule of the screen, so that the keyboard closes while the screen is there.
    @get:Rule(order = 1)
    val keyboard = ClosedKeyboard()

    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val songs = Fixtures.tracks(12, onDevice = 12)
    private val field = hasSetTextAction()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { OpenTuneTheme("dark") { content() } }
        compose.waitForIdle()
    }

    private fun height() = compose.onNode(field).fetchSemanticsNode().boundsInRoot.height

    private fun search(query: String = "") = show {
        SearchScreen(AppState(signedIn = true, searchQuery = query), model, {}, {})
    }

    private fun library() = show {
        LibraryScreen(
            AppState(
                signedIn = true,
                settings = Settings(welcomeDone = true),
                favorites = songs
            ),
            model,
            {},
            {},
            {},
            0,
            {}
        )
    }

    private fun onDevice() = show {
        OnDeviceScreen(AppState(local = songs), model, {}, {}, {}, {}, {}, {})
    }

    private fun addSongs() = show {
        AddSongsSheet(Release("local:p1", "A playlist", "", null), AppState(local = songs), model) {
        }
    }

    private fun assertTheField(placeholder: String) {
        compose.onNode(field).assertIsDisplayed()
        compose.onNode(field and hasText(placeholder)).assertIsDisplayed()
        compose.onNode(field and hasImeAction(ImeAction.Search)).assertIsDisplayed()
        assertEquals(
            "The field is as high as the others",
            56f * compose.density.density,
            height(),
            1f
        )
    }

    @Test fun theSearchTabHasItsPlaceholder() {
        search()
        assertTheField("Tracks, albums, artists")
    }

    @Test fun theLibraryHasThePlaceholderSearch() {
        library()
        assertTheField("Search")
    }

    @Test fun theOnDevicePageHasThePlaceholderSearch() {
        onDevice()
        assertTheField("Search")
    }

    @Test fun theSheetForAddingSongsHasThePlaceholderSearch() {
        addSongs()
        assertTheField("Search")
    }

    /** The button that clears the text has one name in every place, and it empties the field. */
    private fun clearButton(): SemanticsMatcher = hasContentDescription("Clear search")

    @Test fun theSearchTabShowsTheButtonThatClearsTheText() {
        search("abc")
        compose.onNodeWithContentDescription("Clear search").assertIsDisplayed()
    }

    @Test fun theLibraryClearsItsTextWithTheSameButton() = clears(::library)

    @Test fun theOnDevicePageClearsItsTextWithTheSameButton() = clears(::onDevice)

    @Test fun theSheetForAddingSongsClearsItsTextWithTheSameButton() = clears(::addSongs)

    private fun clears(open: () -> Unit) {
        open()
        compose.onAllNodes(clearButton()).let {
            assertEquals("No text, no button", 0, it.fetchSemanticsNodes().size)
        }
        compose.onNode(field).performTextInput("a b")
        compose.waitForIdle()
        compose.onNode(clearButton()).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(clearButton()).fetchSemanticsNodes().size)
        compose.onNode(field and hasText("Search")).assertIsDisplayed()
    }

    /** A text of spaces is text, so the button that clears it shows. */
    @Test fun aTextOfSpacesCanBeCleared() {
        addSongs()
        compose.onNode(field).performTextInput("  ")
        compose.waitForIdle()
        compose.onNode(clearButton()).assertIsDisplayed()
    }
}
