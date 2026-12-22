package io.github.yyan115.opentune

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * One listener signs out in Settings, and another one signs in through the browser on the same
 * phone, against the fake TIDAL. The second one finds an app without anything of the first.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AnotherAccountTest {
    private val fake = FakeTidal()
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(fake).around(LibraryCleanup())
        .around(EmptyDownloadQueue()).around(EmptyPlayer()).around(screen)

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val pages get() = ViewModelProvider(screen.activity)[PagesViewModel::class.java]
    private val accounts = listOf("9", "10")

    private fun text(id: Int) = screen.activity.getString(id)

    @Before fun theFirstListenerHasALibrary() {
        fill(accounts[0], "Secret plans")
        screen.runOnIdle {
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    setupShown = true
                )
            }
            model.clearSearches()
        }
        // The app loads the library by itself when the screen starts, before the lists are filled.
        screen.waitUntil(30_000) {
            fake.log.any { "favorites/artists" in it } && !model.state.value.syncing
        }
        screen.runOnIdle { model.sync() }
        waitForTheLibrary(accounts[0])
    }

    @After fun clean() {
        app.sessions.clearPkce()
        app.library.clearFavorites(app.library.favorites().map(Track::id))
        accounts.forEach(app.library::clearCache)
        screen.runOnIdle { model.clearSearches() }
    }

    /** Puts the library of the account [user] into the fake, with a playlist folder [folder]. */
    private fun fill(user: String, folder: String) {
        val number = user.toInt()
        fake.userId = user
        listOf(fake.tracks, fake.albums, fake.artists).forEach { list ->
            list.clear()
            list.add(number * 100)
        }
        fake.playlists.clear()
        fake.playlists.add("list-of-$user")
        fake.folders.clear()
        fake.folders["folder-of-$user"] = folder
        fake.pages = { path, _ -> """{"id":"$path","title":"Page of $user","rows":[]}""" }
    }

    private fun waitForTheLibrary(user: String) = screen.waitUntil(30_000) {
        val state = model.state.value
        val number = (user.toInt() * 100).toString()
        !state.syncing && state.favorites.map(Track::id) == listOf(number) &&
            state.artists.map { it.id } == listOf(number)
    }

    private fun loadHome(user: String) {
        screen.runOnIdle { pages.load(PageRoute.Home) }
        screen.waitUntil(30_000) { titleOfHome() == "Page of $user" }
    }

    private fun titleOfHome() = pages.state.value[PageRoute.Home.key]?.page?.title

    private fun signOutInSettings() {
        screen.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
        screen.onNode(hasText(text(R.string.settings_connected)) and hasClickAction())
            .performClick()
        screen.waitUntilDisplayed(hasText(text(R.string.signout_confirm)))
        screen.onNodeWithText(text(R.string.signout_confirm)).performClick()
        screen.waitUntil(30_000) { !model.state.value.signedIn }
        screen.waitForIdle()
    }

    private fun signIn() {
        val login = screen.runOnIdle { model.beginBrowserLogin() }
        screen.runOnIdle {
            model.completeBrowserLogin("tidal://login/auth?code=abc&state=${login.state}")
        }
    }

    private fun shown(words: String) =
        screen.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty()

    // Fixes: Library folder of the previous TIDAL account open for the next one
    // Fixes: Home of the previous TIDAL account shown to the next one
    // Fixes: Searches of the previous TIDAL account shown to the next one
    @Test fun theNextListenerFindsNothingOfTheFirst() {
        loadHome(accounts[0])
        screen.runOnIdle {
            model.search("gift")
            model.rememberSearch("gift")
        }
        screen.onNodeWithTag("nav-library").performClick()
        screen.onNode(hasText(text(R.string.label_playlists)) and hasClickAction()).performClick()
        screen.waitUntil(10_000) { shown("Secret plans") }
        screen.onNodeWithText("Secret plans").performClick()
        screen.waitUntil(10_000) { !shown("Playlist list-of-9") }

        signOutInSettings()
        assertEquals("No page is left", null, titleOfHome())
        fill(accounts[1], "Own things")
        signIn()
        waitForTheLibrary(accounts[1])
        screen.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        screen.waitUntil(10_000) { shown("Own things") }
        assertEquals("The folder of the first listener", false, shown("Secret plans"))
        val state = model.state.value
        assertEquals("", state.searchQuery)
        assertEquals(emptyList<String>(), state.recentSearches)
        loadHome(accounts[1])
        val stored = app.library.readableDatabase.rawQuery(
            "SELECT DISTINCT account FROM cloud_cache WHERE account IN ('9', '10')",
            null
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
        assertEquals("The answers that are stored", listOf(accounts[1]), stored)
    }
}
