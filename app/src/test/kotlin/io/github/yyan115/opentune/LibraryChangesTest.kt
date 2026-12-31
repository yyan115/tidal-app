package io.github.yyan115.opentune

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.mockwebserver.MockResponse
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
 * What the listener changes stays on the screen and is known to the app, whatever else runs at that
 * moment.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class LibraryChangesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }
    private val model get() = stage.model

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun words(id: Int, vararg values: Any) = compose.onNodeWithText(stage.text(id, *values))

    private fun there(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun untilThere(text: String) = stage.until("\"$text\" is on the screen") { there(text) }

    /**
     * Lets [time] pass and the app do what it has to do, until it has been quiet for a while. Only
     * the main thread is run: a screen that is away draws nothing, so waiting for it to draw takes
     * seconds.
     */
    private fun settle(time: Duration = Duration.ofMillis(400)) {
        var turns = 0
        var calm = 0
        while (calm < CALM_TURNS) {
            check(turns++ < MOST_TURNS) { "The app stays busy: ${stage.requests.takeLast(6)}" }
            shadowOf(Looper.getMainLooper()).idleFor(time.dividedBy(CALM_TURNS.toLong()))
            Thread.sleep(3)
            val busy = model.state.value.syncing ||
                stage.app.http.dispatcher.runningCallsCount() > 0
            calm = if (busy) 0 else calm + 1
        }
    }

    /** A screen model of its own, as the app has one for each screen that Android opens. */
    private fun screen(): Pair<ViewModelStore, MainViewModel> {
        val store = ViewModelStore()
        val factory = ViewModelProvider.AndroidViewModelFactory(stage.app)
        val loads = stage.asked("favorites/artists?limit=100")
        val opened = compose.runOnIdle {
            ViewModelProvider(store, factory)[MainViewModel::class.java]
        }
        stage.until("its library is read") {
            stage.asked("favorites/artists?limit=100") > loads && !opened.state.value.syncing &&
                stage.app.http.dispatcher.runningCallsCount() == 0
        }
        return store to opened
    }

    // Fixes: Changes made after reopening the app loading the whole library
    // Fixes the kind (table): Changes made after reopening the app loading the whole library
    @Test fun theScreenThatClosesLeavesTheNewOneConnected() {
        val artist = Release("3", "Artist 3", "", type = ReleaseType.ARTIST)
        val album = Release("4", "Album 4", "", type = ReleaseType.ALBUM)
        val changes = listOf<(MainViewModel) -> Unit>(
            { val _ = it.toggleFollow(artist) },
            { val _ = it.favoriteAlbum(album) }
        )
        stage.show()
        // The new screen opens before Android has removed the old one.
        val (before, _) = screen()
        val (after, shown) = screen()
        compose.runOnIdle { before.clear() }
        for (change in changes) {
            settle()
            val asked = stage.requests.size
            compose.runOnIdle { change(shown) }
            settle()
            compose.runOnIdle { shown.checkLibrary() }
            settle()
            val whole = stage.requests.drop(asked).filter { "limit=100" in it }
            assertEquals("The change is known to the app", emptyList<String>(), whole)
        }
        compose.runOnIdle { after.clear() }
    }

    // Fixes: Saved album or followed artist gone for a minute when saved while the library loaded
    // Fixes the kind (table): Saved album or followed artist gone for a minute when saved while the library loaded
    @Test fun whatIsSavedWhileTheLibraryLoadsStays() {
        val header = """{"id":"h","type":"ALBUM_HEADER","album":{"id":5,"title":"Album 5"}}"""
        stage.pages["pages/album"] = stage.page(header)
        stage.pages["pages/artist"] = stage.page(
            """{"id":"h","type":"ARTIST_HEADER","artist":{"id":6,"name":"Artist 6"}}"""
        )
        val theirs = Release("q", "Theirs", "", type = ReleaseType.PLAYLIST, ownerId = "1")
        var held = CountDownLatch(0)
        var list = ""
        var answer: String? = null
        // The answer for the list holds what TIDAL had before the change, and it comes late.
        stage.instead = { line ->
            val saved = when (list) {
                "albums" -> stage.albums.map { """{"item":{"id":$it,"title":"Album $it"}}""" }
                "artists" -> stage.artists.map { """{"item":{"id":$it,"name":"Artist $it"}}""" }
                else -> emptyList()
            }
            val whole = "limit=100&offset" in line || "limit=50&offset" in line
            if (whole && list.isNotEmpty() && list in line.lowercase() && answer == null) {
                val rows = saved.joinToString(",")
                answer = """{"totalNumberOfItems":${saved.size},"items":[$rows]}"""
                held.await(20, TimeUnit.SECONDS)
                MockResponse().setBody(answer!!)
            } else {
                null
            }
        }
        stage.show()
        val saves = listOf(
            Triple("albums", { model.openPage(PageRoute.album("5", "Album 5")) }) {
                words(R.string.album_save).performClick()
            },
            Triple("artists", { model.openPage(PageRoute.artist("6", "Artist 6")) }) {
                words(R.string.artist_follow).performScrollTo().performClick()
            },
            Triple("playlists", { model.open(theirs) }) {
                compose.onNodeWithContentDescription(stage.text(R.string.playlist_save))
                    .performClick()
            }
        )
        for ((name, open, save) in saves) {
            compose.runOnIdle {
                model.closeAll()
                open()
            }
            settle()
            answer = null
            held = CountDownLatch(1)
            list = name
            compose.runOnIdle { model.sync() }
            stage.until("$name: the list is asked for") { answer != null }
            val _ = save()
            stage.until("$name: TIDAL has the change") {
                stage.requests.any { !it.startsWith("GET") && name in it.lowercase() }
            }
            compose.waitForIdle()
            held.countDown()
            stage.until("$name: the load ends") { !model.state.value.syncing }
            list = ""
            val shown = when (name) {
                "albums" -> model.state.value.albums
                "artists" -> model.state.value.artists
                else -> model.state.value.playlists
            }
            assertEquals("$name after the load", 1, shown.size)
        }
    }

    /**
     * The answer for a list is there, and the copy of it is being written, when TIDAL confirms the
     * change of the listener. The list and its copy hold the change afterwards.
     */
    // Fixes the kind (table): Saved album or followed artist gone for a minute when saved while the library loaded
    @Test fun whatIsConfirmedWhileTheCopyIsWrittenStays() {
        stage.show()
        val changes = listOf<Triple<String, () -> Unit, () -> List<Release>>>(
            Triple(
                "albums",
                { model.favoriteAlbum(Release("5", "Five", "", type = ReleaseType.ALBUM)) }
            ) { model.state.value.albums },
            Triple(
                "artists",
                { model.toggleFollow(Release("6", "Six", "", type = ReleaseType.ARTIST)) }
            ) { model.state.value.artists },
            Triple(
                "playlists",
                {
                    model.favoritePlaylist(
                        Release("q", "Theirs", "", type = ReleaseType.PLAYLIST, ownerId = "1")
                    )
                }
            ) { model.state.value.playlists }
        )
        for ((name, change, shown) in changes) {
            settle()
            val confirmed = CountDownLatch(1)
            val written = CountDownLatch(1)
            val sent = stage.requests.size
            stage.before = { line ->
                val isList = "limit=100" in line || "limit=50" in line
                when {
                    name !in line.lowercase() -> Unit

                    !line.startsWith("GET") -> confirmed.await(20, TimeUnit.SECONDS)

                    // No copy can be written from the answer for the list on.
                    isList && written.count > 0 -> holdTheLibrary(written)
                }
            }
            compose.runOnIdle { change() }
            stage.until("$name: the change is sent") {
                stage.requests.drop(sent).any { !it.startsWith("GET") }
            }
            compose.runOnIdle { model.sync() }
            stage.until("$name: the copy waits for the library") { aCopyWaits() }
            confirmed.countDown()
            stage.until("$name: the screen shows the change") { shown().size == 1 }
            written.countDown()
            stage.until("$name: the load ends") { !model.state.value.syncing }
            stage.before = {}
            settle()
            assertEquals("$name after the load", 1, shown().size)
            val copy = checkNotNull(stage.app.library.cache("9", name))
            assertEquals("the copy of $name", shown(), JsonCodec.decodeReleases(copy))
        }
    }

    /** Lets nobody use the library until [end], from the return of this function on. */
    private fun holdTheLibrary(end: CountDownLatch) {
        val held = CountDownLatch(1)
        thread {
            synchronized(stage.app.library) {
                held.countDown()
                end.await(20, TimeUnit.SECONDS)
            }
        }
        held.await(20, TimeUnit.SECONDS)
    }

    private fun aCopyWaits() = Thread.getAllStackTraces().any { (thread, stack) ->
        thread.state == Thread.State.BLOCKED && stack.firstOrNull()?.methodName == "cache"
    }

    private companion object {
        const val CALM_TURNS = 40
        const val MOST_TURNS = 5_000
    }
}
