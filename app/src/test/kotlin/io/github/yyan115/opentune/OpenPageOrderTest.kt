package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a listener opens is on the screen at once, whatever is open already, and Back shows what was
 * there before. The whole app is drawn, and every tap is one on the screen.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class OpenPageOrderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    // The usual maker of the models keeps the app of the first test of the run.
    private val models by lazy {
        ViewModelProvider(compose.activity, ViewModelProvider.AndroidViewModelFactory(app))
    }
    private val model get() = models[MainViewModel::class.java]
    private val server = promptServer()

    private val session = object : SessionStore {
        override fun read() = Session("a", "r", System.currentTimeMillis() + 3_600_000, "9", "IN")
        override fun write(session: Session) = Unit
        override fun clear() = Unit
    }

    /** The cards that stand on every page of TIDAL, with what a tap on each of them opens. */
    private val cards = mapOf(
        ReleaseType.ALBUM to "Page of pages/album",
        ReleaseType.ARTIST to "Page of pages/artist",
        ReleaseType.MIX to "Page of pages/mix",
        ReleaseType.PLAYLIST to "PLAYLIST card"
    )
    private val row = cards.keys.joinToString(",") {
        """{"type":"$it","item":{"id":"7","uuid":"7","title":"$it card","name":"$it card"}}"""
    }

    private fun answer(url: HttpUrl): String {
        val path = url.encodedPath.substringAfter("/v1/")
        if (path == "pages/long") {
            val rows = (0 until 30).joinToString(",") {
                """{"modules":[{"id":"m$it","title":"Row $it","type":"MIXED_TYPES_LIST",
                    "pagedList":{"totalNumberOfItems":4,"items":[$row]}}]}"""
            }
            return """{"title":"Page of $path","rows":[$rows]}"""
        }
        if (path.startsWith("pages/")) {
            return """{"title":"Page of $path","rows":[{"modules":[{"id":"m","title":"Row",
                "type":"MIXED_TYPES_LIST",
                "pagedList":{"totalNumberOfItems":4,"items":[$row]}}]}]}"""
        }
        val songs = if (path == "playlists/8/items") listOf(1, 2) else emptyList()
        val items = songs.drop(url.queryParameter("offset")?.toInt() ?: 0)
            .take(url.queryParameter("limit")?.toInt() ?: 100)
            .map { """{"type":"track","item":{"id":$it,"title":"Song $it"}}""" }
        return """{"totalNumberOfItems":${songs.size},"items":$items}"""
    }

    /** The changes that arrived at TIDAL. Their answers wait until [answers] is open. */
    private val changes = AtomicInteger()

    @Volatile private var answers = CountDownLatch(0)

    @Before fun start() {
        // The model asks for the playback service, which does not run here.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method != "GET") {
                    changes.incrementAndGet()
                    check(answers.await(1, TimeUnit.MINUTES)) { "The answers stay closed" }
                }
                return MockResponse().setHeader("ETag", "\"1\"")
                    .setBody(answer(request.requestUrl!!))
            }
        }
        server.start()
        app.settings.update {
            it.copy(
                welcomeDone = true,
                setupPending = false,
                checkUpdates = false,
                offline = false
            )
        }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                session,
                app.http,
                apiBase = server.url("/v1/").toString(),
                authBase = server.url("/oauth/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
        )
        val _ = models[PagesViewModel::class.java]
        compose.setContent {
            val state by model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") { OpenTuneRoot(model, state) }
        }
    }

    @After fun stop() {
        answers.countDown()
        app.settings.update { it.copy(offline = false) }
        app.replaceTidal(null)
        server.shutdown()
    }

    /** The title of a page of TIDAL, or the title above the songs of a release. */
    private fun title(text: String) = if (text.startsWith("Page of")) {
        hasText(text)
    } else {
        hasText(text) and hasAnyAncestor(hasTestTag("detail-header"))
    }

    /** Waits for [condition] while the main thread works, and says [what] did not come. */
    private fun until(what: String, condition: () -> Boolean) = try {
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            condition()
        }
    } catch (error: ComposeTimeoutException) {
        throw AssertionError(what, error)
    }

    private fun assertShown(text: String, moment: String) {
        until("$moment: \"$text\" is not on the screen") {
            compose.onAllNodes(title(text)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(title(text)).assertIsDisplayed()
    }

    private fun tap(card: ReleaseType) = compose.onNodeWithText("$card card").performClick()

    private fun back() = compose.runOnIdle {
        compose.activity.onBackPressedDispatcher.onBackPressed()
    }

    // Fixes: Playlist opening behind the page that it was tapped on
    @Test fun aPlaylistThatIsTappedOnAPageOpensInFrontOfIt() {
        compose.runOnIdle { model.openPage(PageRoute.path("pages/hits")) }
        assertShown(HITS, "View all of a row")
        val _ = tap(ReleaseType.PLAYLIST)
        assertShown("PLAYLIST card", "After a tap on the playlist")
        back()
        assertShown(HITS, "After Back")
    }

    // Fixes the kind (table): Playlist opening behind the page that it was tapped on
    @Test fun everyCardOpensInFrontOfWhateverIsOpen() {
        val below = mapOf<String, () -> Unit>(
            "a page" to {},
            "an artist and a page" to {
                model.open(Release("7", "Artist", "", type = ReleaseType.ARTIST))
            },
            "a playlist and a page" to {
                model.open(Release("8", "Other", "", type = ReleaseType.PLAYLIST))
            }
        )
        for (offline in listOf(false, true)) {
            for ((name, open) in below) {
                for ((card, page) in cards) {
                    val moment = "Over $name${if (offline) " in offline mode" else ""}, $card"
                    compose.runOnIdle {
                        model.settings { it.copy(offline = offline) }
                        model.closeAll()
                        open()
                        model.openPage(PageRoute.path("pages/hits"))
                    }
                    assertShown(HITS, moment)
                    val _ = tap(card)
                    // Without a connection the app lists the songs of an album itself.
                    val opened = if (offline && card == ReleaseType.ALBUM) "$card card" else page
                    assertShown(opened, moment)
                    back()
                    assertShown(HITS, "$moment, after Back")
                }
            }
        }
    }

    /**
     * The listener changes a playlist, leaves it and opens a page before TIDAL has answered. The
     * answer belongs to the playlist, so the page stays and the playlist does not come back.
     */
    // Fixes: Playlist opening again after it was left, or the next page closing, when saving a change to it took long
    // Fixes the kind (table): Playlist opening again after it was left, or the next page closing, when saving a change to it took long
    @Test fun aLateAnswerForAPlaylistLeavesTheOtherPagesAlone() {
        val mine = Release("8", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9")
        val late = mapOf<String, () -> Job>(
            "a new name" to { model.renamePlaylist(mine, "Yours") },
            "a song that moves" to { model.moveInPlaylist(mine, 0, 1) },
            "a song that leaves" to { model.removeFromPlaylist(mine, Track("1", "Song 1", ""), 0) },
            "a new song" to { model.addToPlaylist(mine, Track("3", "Song 3", "")) },
            "the playlist is deleted" to { model.deletePlaylist(mine) }
        )
        for ((name, change) in late) {
            compose.runOnIdle { model.open(mine) }
            until("$name: the songs do not come") { model.state.value.detailTracks.size == 2 }
            answers = CountDownLatch(1)
            val before = changes.get()
            val job = compose.runOnIdle { change() }
            until("$name: TIDAL is not asked") { changes.get() > before }
            back()
            compose.runOnIdle { model.openPage(PageRoute.path("pages/hits")) }
            assertShown(HITS, name)
            answers.countDown()
            until("$name: the answer is not read") { job.isCompleted }
            assertShown(HITS, "$name, after the answer")
            back()
            compose.waitForIdle()
            assertEquals(
                "$name: the playlist is open again",
                0,
                compose.onAllNodes(hasTestTag("detail-list")).fetchSemanticsNodes().size
            )
        }
    }

    /**
     * The listener opens a playlist on a page, deletes it and opens the same page again before
     * TIDAL has answered. The page stays where the listener has scrolled to, and Back leads on and
     * not to the page itself.
     */
    @Test fun aPageStaysAsItIsWhenThePlaylistBelowItIsDeleted() {
        val mine = Release("8", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9")
        compose.runOnIdle {
            model.openPage(PageRoute.path("pages/long"))
            model.open(mine)
        }
        until("The songs do not come") { model.state.value.detailTracks.size == 2 }
        answers = CountDownLatch(1)
        val job = compose.runOnIdle { model.deletePlaylist(mine) }
        until("TIDAL is not asked") { changes.get() > 0 }
        compose.runOnIdle { model.openPage(PageRoute.path("pages/long")) }
        assertShown("Page of pages/long", "Over the playlist")
        compose.onNodeWithTag("page-list").performScrollToIndex(20)
        compose.onNodeWithText("Row 20").assertIsDisplayed()
        answers.countDown()
        until("The answer is not read") { job.isCompleted }
        compose.waitForIdle()
        compose.onNodeWithText("Row 20").assertIsDisplayed()
        back()
        compose.waitForIdle()
        assertEquals("The page after Back", null, model.state.value.opened.top)
    }

    private companion object {
        const val HITS = "Page of pages/hits"
    }
}
