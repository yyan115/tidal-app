package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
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
import io.github.yyan115.opentune.core.TidalLink
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.PlaybackState
import io.github.yyan115.opentune.ui.Windows
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
import org.robolectric.util.ReflectionHelpers

/**
 * What a listener opens is on the screen at once, whatever is open already, and Back shows what was
 * there before. The whole app is drawn, and every tap is one on the screen, on a link of TIDAL or
 * on a notification.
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
        if (path == "tracks/5") {
            return """{"id":5,"title":"Song 5","album":{"id":9,"title":"Album"}}"""
        }
        if (path == "albums/9/tracks") {
            return """{"totalNumberOfItems":1,"items":[{"id":5,"title":"Song 5"}]}"""
        }
        val songs = when (path) {
            "playlists/8/items" -> listOf(1, 2)
            "playlists/12/items" -> (1..12).toList()
            else -> emptyList()
        }
        val items = songs.drop(url.queryParameter("offset")?.toInt() ?: 0)
            .take(url.queryParameter("limit")?.toInt() ?: 100)
            .map { """{"type":"track","item":{"id":$it,"title":"Song $it"}}""" }
        return """{"totalNumberOfItems":${songs.size},"items":$items}"""
    }

    /** The changes that arrived at TIDAL. Their answers wait until [answers] is open. */
    private val changes = AtomicInteger()

    /** The requests for what a link names. TIDAL knows no video and nothing with the id 404. */
    private val named = AtomicInteger()

    @Volatile private var answers = CountDownLatch(0)

    @Before fun open() {
        // The model asks for the playback service, which does not run here.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method != "GET") {
                    changes.incrementAndGet()
                    check(answers.await(1, TimeUnit.MINUTES)) { "The answers stay closed" }
                }
                val path = request.requestUrl!!.encodedPath
                if ("/artists/" in path) {
                    named.incrementAndGet()
                    check(answers.await(1, TimeUnit.MINUTES)) { "The answers stay closed" }
                }
                if ("/videos/" in path || path.endsWith("/404")) {
                    return MockResponse().setResponseCode(404)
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
            OpenTuneTheme("dark") {
                key(start.value) {
                    OpenTuneRoot(
                        model,
                        if (loaded.value) state.copy(playback = playback) else state,
                        showDownloadQueue = way.value == DOWNLOADS,
                        onDownloadQueueShown = { way.value = "" },
                        showPlayer = way.value == PLAYER,
                        onPlayerShown = { way.value = "" },
                        link = when (way.value) {
                            LINK -> TidalLink(TidalLink.Type.ARTIST, "7")
                            NOWHERE -> TidalLink(TidalLink.Type.ARTIST, "404")
                            SONG -> TidalLink(TidalLink.Type.TRACK, "5")
                            else -> null
                        },
                        onLinkTaken = { way.value = "" }
                    )
                }
            }
        }
    }

    @After fun stop() {
        answers.countDown()
        app.settings.update { it.copy(offline = false) }
        app.replaceTidal(null)
        server.shutdown()
    }

    /** The tap outside the screens that the root has to answer, or an empty text. */
    private val way = mutableStateOf("")

    /** Whether the player holds a song. */
    private val loaded = mutableStateOf(false)
    private val playback = PlaybackState(listOf(Track("1", "Song 1", "Artist")), known = true)

    /** The number of the start of the app. A new one forgets what the screens remember. */
    private val start = mutableIntStateOf(0)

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

    private val mine = Release("8", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9")

    private fun press(name: Int, vararg values: String) {
        compose.onNodeWithContentDescription(compose.activity.getString(name, *values))
            .performClick()
    }

    private fun words(name: Int) = compose.onNodeWithText(compose.activity.getString(name))

    /** What can lie over a playlist, with the taps that open it. */
    private val covers = mapOf<String, () -> Any>(
        "nothing" to {},
        VIDEO to {
            model.open(Release("55", "V", "", type = ReleaseType.VIDEO))
            until("The page of the video does not come to rest") {
                val reason = compose.activity.getString(R.string.error_http_not_found)
                compose.onAllNodes(hasText(reason)).fetchSemanticsNodes().isNotEmpty()
            }
        },
        FULL_PLAYER to { compose.onNodeWithTag("mini-player").performClick() },
        "Settings" to { press(R.string.nav_settings) },
        "the credits" to {
            model.showCredits("tracks", "1", "Song 1")
            until("The credits do not come") { model.state.value.credits?.loading == false }
        },
        "the songs to add" to { compose.onNodeWithTag("add-songs").performClick() },
        "the question whether the music stops" to {
            compose.onNodeWithTag("mini-player").performClick()
            press(R.string.player_track_options)
            words(R.string.player_stop).performClick()
            words(R.string.player_stop_title).assertIsDisplayed()
        },
        "the menu of a song" to {
            compose.onNodeWithTag("detail-list").performScrollToIndex(1)
            press(R.string.track_options, "Song 1")
        },
        // The page of the playlist and the library draw these two themselves.
        DOWNLOAD_ALL to {
            model.open(mine.copy(id = "12", title = "Many"))
            until("The many songs do not come") { model.state.value.detailTracks.size == 12 }
            compose.onNodeWithTag("download-all").performClick()
            until("The question does not come") {
                compose.onAllNodes(downloadAll).fetchSemanticsNodes().isNotEmpty()
            }
        },
        "the order menu of the library" to {
            words(R.string.nav_library).performClick()
            press(R.string.library_sort_by, compose.activity.getString(R.string.sort_recent))
        }
    )

    /** Starts the app again with the playlist open, and opens [cover] over it. */
    private fun cover(cover: String) {
        loaded.value = true
        compose.runOnIdle {
            start.intValue++
            model.closeVideo()
            model.dismissCredits()
            model.closeAll()
            model.open(mine)
        }
        until("The songs below $cover do not come") { model.state.value.detailTracks.size == 2 }
        // The playback service does not run here, and the app says so once.
        compose.runOnIdle { model.messageShown() }
        val _ = covers.getValue(cover)()
        compose.waitForIdle()
    }

    /**
     * The tap asks for one page, whatever the listener left open. A window that stays would lie
     * over that page. A question with a text field never comes to rest here, so the test on a phone
     * leaves one open.
     */
    // Fixes: Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
    // Fixes the kind (table): Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
    @Test fun aTapOutsideTheScreensShowsItsPageInFrontOfEverything() {
        val pages = mapOf(
            LINK to hasText("Page of pages/artist"),
            DOWNLOADS to hasText(compose.activity.getString(R.string.downloads_queue_title)),
            PLAYER to hasTestTag("player-title")
        )
        for ((tap, page) in pages) {
            var alone = 0
            for (cover in covers.keys) {
                val moment = "$tap over $cover"
                cover(cover)
                way.value = tap
                until("$moment: the page is not there") {
                    compose.onAllNodes(page).fetchSemanticsNodes().isNotEmpty()
                }
                val windows = compose.onAllNodes(isRoot()).fetchSemanticsNodes().size
                if (cover == "nothing") alone = windows
                assertEquals("$moment: windows", alone, windows)
                assertEquals("$moment: the video", null, model.state.value.video)
                compose.runOnIdle { way.value = "" }
            }
        }
    }

    /**
     * A link to a song shows its album and plays the song. The page is there first, so that the
     * listener sees where they are when the sound starts.
     */
    @Test fun thePageOfALinkIsThereWhenItsSongStarts() {
        val atStart = CopyOnWriteArrayList<String>()
        val watch = CoroutineScope(Dispatchers.Unconfined).launch {
            model.state.collect {
                if (it.playback.source == "Album") atStart += it.opened.top?.key.orEmpty()
            }
        }
        way.value = SONG
        until("The song does not start") { atStart.isNotEmpty() }
        watch.cancel()
        assertEquals(PageRoute.album("9", "Album").key, atStart.first())
    }

    private fun shows(page: SemanticsMatcher) =
        compose.onAllNodes(page).fetchSemanticsNodes().isNotEmpty()

    private fun type(field: SemanticsMatcher, words: String) {
        compose.onNode(field).performSemanticsAction(SemanticsActions.SetText) {
            val _ = it(AnnotatedString(words))
        }
        compose.waitForIdle()
    }

    private fun text(name: Int) = compose.activity.getString(name)

    /** Taps a link whose answer waits at TIDAL until [answers] opens. */
    private fun tapALinkThatStillLoads() {
        named.set(0)
        answers = CountDownLatch(1)
        way.value = LINK
        until("TIDAL is not asked") { named.get() > 0 }
    }

    /** Lets the answer of a link come while the app is away and draws nothing. */
    private fun aLinkArrivesWhileTheAppIsAway() {
        tapALinkThatStillLoads()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        answers.countDown()
        until("The answer is not read") { model.state.value.linkArrived }
    }

    /**
     * The answer of a link comes while the app is away, and the listener comes back with a tap on a
     * notification. The screen learns of both when it is drawn again, and the tap is the later one.
     */
    @Test fun aNotificationAfterALinkThatArrivedWhileAwayGetsWhatItAsksFor() {
        val pages = mapOf(
            PLAYER to hasTestTag("player-title"),
            DOWNLOADS to hasText(text(R.string.downloads_queue_title))
        )
        for ((tap, page) in pages) {
            cover("nothing")
            aLinkArrivesWhileTheAppIsAway()
            compose.runOnUiThread { way.value = tap }
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            until("$tap: the page is not there") { shows(page) }
            compose.waitForIdle()
            if (tap == PLAYER) {
                press(R.string.player_close)
                until("The full player does not close") { !shows(page) }
                assertShown("Page of pages/artist", "Below the player")
            } else {
                back()
                until("Back does not close the download queue") { !shows(page) }
            }
        }
    }

    /**
     * What the listener is in the middle of when the answer for a link comes: what they do while
     * the link loads, what of it is on the screen, and how they end it. The test of the model holds
     * the other orders, and the test on a phone types a name.
     */
    private class Work(val meanwhile: () -> Any, val there: SemanticsMatcher, val end: () -> Any)

    private val downloadAll by lazy {
        hasText(compose.activity.resources.getQuantityString(R.plurals.download_all_title, 12, 12))
    }

    private val works by lazy {
        mapOf(
            "a question of a screen opened after the tap" to Work(
                meanwhile = covers.getValue(DOWNLOAD_ALL),
                there = downloadAll,
                end = { words(R.string.action_cancel).performClick() }
            ),
            "a question of the root opened after the tap" to Work(
                meanwhile = covers.getValue("the question whether the music stops"),
                there = hasText(text(R.string.player_stop_title)),
                end = { words(R.string.action_cancel).performClick() }
            )
        )
    }

    /** Taps a link, lets the listener go on while it loads, and lets the answer come. */
    private fun aLinkArrivesLate(meanwhile: () -> Any) {
        tapALinkThatStillLoads()
        val _ = meanwhile()
        compose.waitForIdle()
        answers.countDown()
    }

    // Fixes: Half-typed name lost when a TIDAL link was opened
    // Fixes the kind (table): Half-typed name lost when a TIDAL link was opened
    @Test fun aLinkThatArrivesLateWaitsForWhatTheListenerIsDoing() {
        val page = hasText("Page of pages/artist")
        for ((name, work) in works) {
            cover("nothing")
            aLinkArrivesLate(work.meanwhile)
            until("$name: the link does not wait") { model.state.value.waitingLink != null }
            compose.waitForIdle()
            compose.onNode(work.there).assertIsDisplayed()
            assertEquals("$name: the page is open already", false, shows(page))
            val _ = work.end()
            until("$name: the page is not there") { shows(page) }
            assertEquals("$name: it waits still", null, model.state.value.waitingLink)
        }
    }

    /** The time is saved at each key, so nothing is lost when the page closes for the link. */
    @Test fun aTimeTypedToAvoidRepeatsHoldsNoLink() {
        app.settings.update { it.copy(avoidRepeatMinutes = 100) }
        cover("nothing")
        press(R.string.nav_settings)
        compose.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasText(text(R.string.settings_repeats)))
        words(R.string.settings_repeats).performClick()
        compose.onNodeWithTag("repeats-list").performScrollToNode(hasTestTag("repeats-days"))
        type(hasTestTag("repeats-days"), "3")
        aLinkArrivesLate {}
        until("The link waits for the page of the settings") {
            shows(hasText("Page of pages/artist"))
        }
        assertEquals(3 * 1440 + 100, app.settings.state.value.avoidRepeatMinutes)
    }

    /** A menu asks for nothing that the listener would lose, so it closes for the page. */
    @Test fun aLinkThatArrivesLateClosesAMenuThatWasOpenedAfterTheTap() {
        cover("nothing")
        aLinkArrivesLate(covers.getValue("the menu of a song"))
        until("The page is not there") { shows(hasText("Page of pages/artist")) }
        assertEquals("The windows", 1, compose.onAllNodes(isRoot()).fetchSemanticsNodes().size)
    }

    @Test fun aLaterTapOnTheNotificationForgetsTheLinkThatWaits() {
        cover("nothing")
        aLinkArrivesLate(covers.getValue(DOWNLOAD_ALL))
        until("The link does not wait") { model.state.value.waitingLink != null }
        way.value = PLAYER
        until("The player is not there") { shows(hasTestTag("player-title")) }
        compose.waitForIdle()
        assertEquals(null, model.state.value.waitingLink)
        assertEquals("The page of the link", false, shows(hasText("Page of pages/artist")))
    }

    /**
     * A finger can catch the player while it closes and push it up again. It is then open, and
     * closes as an open player does.
     */
    // Fixes: Full player that Back and its button could not close after a swipe up while it closed
    // Fixes the kind (table): Full player that Back and its button could not close after a swipe up while it closed
    @Test fun aPlayerThatIsPushedUpWhileItClosesIsOpenAndClosesAgain() {
        val player = hasTestTag("player-title")
        cover(FULL_PLAYER)
        for (closing in listOf(16L, 64L, 128L)) {
            val moment = "Caught after $closing ms"
            compose.mainClock.autoAdvance = false
            press(R.string.player_close)
            compose.mainClock.advanceTimeBy(closing)
            // Near the bottom, where the player still is while it slides away.
            compose.onNodeWithTag("player-container").performTouchInput {
                val at = Offset(centerX, height * 0.92f)
                swipe(at, at - Offset(0f, height * 0.6f), durationMillis = 100)
            }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertEquals("$moment: the finger opens it", true, shows(player))
            press(R.string.player_close)
            until("$moment: it does not close") { !shows(player) }
            compose.onNodeWithTag("mini-player").performClick()
            until("$moment: it does not open again") { shows(player) }
        }
    }

    /** A later link that TIDAL does not know takes nothing away, so the first one still waits. */
    @Test fun aLaterLinkThatLeadsNowhereKeepsTheOneThatWaits() {
        cover("nothing")
        aLinkArrivesLate(covers.getValue(DOWNLOAD_ALL))
        until("The link does not wait") { model.state.value.waitingLink != null }
        way.value = NOWHERE
        until("The later link does not fail") {
            model.state.value.message == text(R.string.link_failed)
        }
        words(R.string.action_cancel).performClick()
        until("The page of the first link does not open") {
            shows(hasText("Page of pages/artist"))
        }
    }

    private fun dismiss() = compose.runOnIdle { models[Windows::class.java].closeAll() }

    /** How the listener closes what hides the messages. The full player is a window of its own. */
    private val closings = mapOf<String, () -> Unit>(
        VIDEO to ::back,
        FULL_PLAYER to { press(R.string.player_close) },
        "the credits" to { dismiss() },
        "the songs to add" to { dismiss() },
        "the question whether the music stops" to {
            dismiss()
            press(R.string.player_close)
        },
        "the menu of a song" to { dismiss() },
        DOWNLOAD_ALL to { dismiss() },
        "the order menu of the library" to { dismiss() }
    )

    /** Every text of every window, without [message]. */
    private fun seen(message: String) =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), true)
            .fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.Text] }.map { it.text }
            .filter { it != message }

    /**
     * A question of Android, such as the one for a permission, pauses the app. A window without the
     * focus alone hides nothing: Android can leave the app without it until the next touch.
     */
    @Test fun aMessageOfALinkWaitsForTheAppAndNotForTheFocusOfItsWindow() {
        val message = compose.activity.getString(R.string.link_failed)
        fun shows() = compose.onAllNodes(hasText(message)).fetchSemanticsNodes().isNotEmpty()
        fun focus(has: Boolean) {
            val root: Any = ReflectionHelpers
                .callInstanceMethod(compose.activity.window.decorView, "getViewRootImpl")
            ReflectionHelpers.callInstanceMethod<Unit>(
                root,
                "windowFocusChanged",
                ReflectionHelpers.ClassParameter.from(Boolean::class.java, has)
            )
            compose.waitForIdle()
            assertEquals(has, compose.activity.hasWindowFocus())
        }
        cover("nothing")
        focus(false)
        way.value = NOWHERE
        until("The message waits for the focus") { shows() }
        focus(true)
        compose.runOnIdle { model.messageShown() }
        until("The message stays") { !shows() }

        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.STARTED)
        way.value = NOWHERE
        until("The link did not fail") { model.state.value.message == message }
        // A message that shows is over after ten seconds.
        compose.mainClock.advanceTimeBy(15_000)
        compose.waitForIdle()
        assertEquals("Below a question of Android", message, model.state.value.message)
        scenario.moveToState(Lifecycle.State.RESUMED)
        until("The message does not show afterwards") { shows() }
        compose.runOnIdle { model.messageShown() }
    }

    /**
     * What a link names has to be asked for, and it may not be there. Nothing closes before that is
     * known, and nothing closes for a link that leads nowhere. A video, the full player, a sheet, a
     * menu and a question hide the message about it, so it shows when they close.
     */
    // Fixes: Player, menu or Settings closed by a TIDAL link that cannot be opened
    // Fixes the kind (table): Player, menu or Settings closed by a TIDAL link that cannot be opened
    @Test fun aLinkThatLeadsNowhereLeavesEverythingAsItWas() {
        val message = compose.activity.getString(R.string.link_failed)
        fun shows() = compose.onAllNodes(hasText(message)).fetchSemanticsNodes().isNotEmpty()
        for (cover in covers.keys) {
            cover(cover)
            val before = seen(message)
            val video = model.state.value.video
            named.set(0)
            answers = CountDownLatch(1)
            way.value = NOWHERE
            until("$cover: TIDAL is not asked") { named.get() > 0 }
            assertEquals("$cover: while the link loads", before, seen(message))
            answers.countDown()
            until("$cover: the link did not fail") { model.state.value.message == message }
            compose.waitForIdle()
            assertEquals("$cover: after the answer", before, seen(message))
            assertEquals("$cover: the video", video, model.state.value.video)
            closings[cover]?.let { close ->
                assertEquals("$cover: the message lies below it", false, shows())
                close()
            }
            if (cover == "nothing" || cover in closings) {
                until("$cover: the message does not show") { shows() }
            }
            compose.runOnIdle { model.messageShown() }
        }
    }

    private companion object {
        const val HITS = "Page of pages/hits"
        const val VIDEO = "a music video"
        const val FULL_PLAYER = "the full player"
        const val NOWHERE = "a link that leads nowhere"
        const val SONG = "a link to a song"
        const val DOWNLOAD_ALL = "the question to download a whole playlist"
        const val NAME = "Half a na"
        const val LINK = "a link of TIDAL"
        const val DOWNLOADS = "the notification of a download"
        const val PLAYER = "the notification of the player"
    }
}
