package io.github.yyan115.opentune

import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The lists of songs at the size of an album and at the size of a library of ten thousand songs:
 * the saved tracks, a playlist and the play queue. The same steps run at every size. Each step ends
 * within its time, the screen never freezes, and the list takes no more memory than its songs need.
 */
@UnstableApi
@RunWith(Parameterized::class)
class LongListsTest(private val size: Int) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} songs")
        fun sizes() = listOf(8, 500, 1_000, 5_000, 10_000)
        private const val TAG = "LongListsTest"

        /**
         * The time of a step that the listener waits for, and of loading a list, which asks the
         * service for a hundred songs at a time.
         */
        private const val MAX_STEP_MS = 5_000L
        private const val MAX_LOAD_MS_PER_PAGE = 600L

        /** How long the threads of the app may take to come to rest behind a step. */
        private const val REST_MS = 20_000L

        /**
         * What a list may hold in memory: a fixed part for its screen and a part for each song. The
         * play queue holds the most, up to 6 MB with eight songs and 42 MB with ten thousand.
         */
        private const val MAX_GROWTH_MB = 10
        private const val MAX_GROWTH_KB_PER_SONG = 4
        private const val SONG_SECONDS = 240
        private const val LOG_LINE = 280

        /** A collection that frees less than this has found no garbage worth a further one. */
        private const val FREED_BYTES = 256 * 1024
    }

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val newPlayer = NewPlayer()

    @get:Rule(order = -1)
    val tidal = FakeTidal()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private var started = 0L
    private var before = 0L
    private var most = 0L

    private fun reading() = HeldMemory.afterACollection()

    /**
     * Waits until the threads of the players have done the work that they were given. A new order
     * of the queue replaces all its songs, and the thread of the player takes the former ones out
     * of its list after the step.
     */
    private fun playersAreDone() {
        val players = Thread.getAllStackTraces().keys.filterIsInstance<HandlerThread>()
            .filter { it.name == "ExoPlayer:Playback" }
        for (player in players) {
            val done = CountDownLatch(1)
            // The thread of a player that was released takes no more work.
            if (Handler(player.looper ?: continue).post(done::countDown)) {
                val finished = runCatching {
                    compose.waitUntilWhileThePhoneRuns(MAX_STEP_MS) {
                        done.count == 0L || !player.isAlive
                    }
                }
                assertTrue(
                    "The player is still at work $MAX_STEP_MS ms after a step with $size songs",
                    finished.isSuccess
                )
            }
        }
    }

    /**
     * What the app holds in memory. Android collects the garbage while the app goes on, and it
     * takes everything that the app makes during a collection for held. So the app comes to rest
     * first, and the readings go on until three in a row free nothing more. A reading that is not
     * above [known] changes no maximum, so it ends them as well.
     */
    private fun held(known: Long = 0): Long {
        compose.waitForIdle()
        playersAreDone()
        // The players tell the screen what they did.
        compose.waitForIdle()
        // The queue is written behind a step, and its text is megabytes until it is on the device.
        assertTrue(
            "The app is still at work $REST_MS ms after a step with $size songs",
            AppThreads.awaitFree(REST_MS)
        )
        var least = reading()
        var same = 0
        while (same < 3 && least > known) {
            val next = reading()
            same = if (next < least - FREED_BYTES) 0 else same + 1
            least = minOf(least, next)
        }
        return least
    }

    @Before fun begin() {
        // Every check runs the small sizes, and the run of the night all of them, see
        // scripts/run_device_tests.sh.
        val sizes = InstrumentationRegistry.getArguments().getString("listSizes")?.split(",")?.map {
            it.trim().toInt()
        }
            ?: sizes()
        assumeTrue("This size runs in the nightly run", size in sizes)
        tidal.logs = { false }
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, setupPending = false, offline = false) }
        }
        compose.awaitThePlayer(model)
        started = System.currentTimeMillis()
        before = held()
        most = before
    }

    // The clock counts a stop of the phone a moment after it ended, so it looks twice more first.
    private fun stoodStillSoFar(): Long {
        val clock = PhoneClock.phone
        val looks = clock.counts()
        while (clock.counts() < looks + 2) Thread.sleep(10)
        return clock.stoodStill()
    }

    /**
     * Runs [act], waits for [done] and writes how long it took. A step that takes longer than
     * [limit] fails the test. The time in which the phone stood still is none of the step's.
     */
    private fun step(
        name: String,
        limit: Long = MAX_STEP_MS,
        act: () -> Unit,
        done: () -> Boolean
    ) {
        val stood = stoodStillSoFar()
        val from = System.currentTimeMillis()
        act()
        compose.waitUntilWhileThePhoneRuns(maxOf(limit * 4, 20_000)) { done() }
        val end = System.currentTimeMillis()
        val took = end - from - (stoodStillSoFar() - stood)
        most = maxOf(most, held(most))
        Log.i(TAG, "$size songs, $name: $took ms, ${(most - before) / 1024 / 1024} MB")
        assertTrue("$name took $took ms with $size songs, and it may take $limit ms", took <= limit)
    }

    @After fun nothingFroze() {
        if (started == 0L) return
        val growth = (most - before) / 1024
        val freezes = app.debugLog.entries().filter {
            it.at >= started && "main thread blocked" in it.text
        }.map { it.text }
        // The log of a job shows the start of each of the first lines of a failure, so the place of
        // the freeze is broken into lines.
        assertTrue(
            "The screen froze with $size songs\n" +
                freezes.joinToString("\n") { it.chunked(LOG_LINE).joinToString("\n") },
            freezes.isEmpty()
        )
        val allowed = MAX_GROWTH_MB * 1024L + size * MAX_GROWTH_KB_PER_SONG
        assertTrue(
            "A list of $size songs held $growth KB, and it may hold $allowed KB",
            growth <= allowed
        )
    }

    private fun pages() = (size + 99) / 100

    /**
     * Goes to the last song with the scrollbar, as a listener does. A list of a few songs has none.
     */
    private fun scrollToTheEnd(list: String) {
        if (size < 100) {
            compose.onNodeWithTag(list).performScrollToNode(hasText("Song $size"))
        } else {
            compose.onNodeWithTag(
                "fast-scroll"
            ).performSemanticsAction(SemanticsActions.SetProgress) { val _ = it(1f) }
        }
    }

    private fun shown(text: String) =
        compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    // Fixes: Last song hidden with the scrollbar at the end of a long list
    @Test fun savedTracks() {
        tidal.tracks.addAll(1..size)
        // The app looks for changes by itself when it opens, and a call that comes while it does is
        // passed over.
        step("load the saved tracks", 2_000 + pages() * MAX_LOAD_MS_PER_PAGE, {}) {
            (
                model.state.value.favorites.count { it.title.startsWith("Song ") } == size
                ).also { loaded ->
                if (!loaded && !model.state.value.syncing) {
                    model.sync()
                }
            }
        }
        step("open the library", act = {
            compose.onNodeWithTag("nav-library").performClick()
        }) { shown("Song 1") }
        step("scroll to the last song", act = {
            scrollToTheEnd("library-list")
        }) { shown("Song $size") }
        step("scroll back to the top", act = {
            compose.onNodeWithTag("library-list").performScrollToIndex(0)
        }) { shown("Song 1") }
        step("take a song out", act = {
            compose.runOnIdle {
                model.favorite(model.state.value.favorites.first { it.title == "Song 1" })
            }
        }) { model.state.value.favorites.none { it.title == "Song 1" } && 1 !in tidal.tracks }
    }

    @Test fun aPlaylist() {
        tidal.playlistItems["long"] = java.util.concurrent.CopyOnWriteArrayList((1..size).toList())
        // The pages of songs are written down, one short line for each.
        tidal.logs = { it == "playlists/long/items" }
        step("open the playlist", 2_000 + pages() * MAX_LOAD_MS_PER_PAGE, {
            compose.runOnIdle {
                model.open(
                    Release("long", "Long playlist", "Listener", type = ReleaseType.PLAYLIST)
                )
            }
        }) { model.state.value.detailTracks.size == size }
        // On a small screen the first song is below the cover and the buttons of the playlist.
        step("show the first song", act = {
            compose.onNodeWithTag("detail-list").performScrollToNode(hasText("Song 1"))
        }) { shown("Song 1") }
        step("scroll to the last song", act = {
            scrollToTheEnd("detail-list")
        }) { shown("Song $size") }
        // Below another page the playlist keeps its songs and its place.
        val asked = tidal.log.count { "playlists/long/items" in it }
        assertTrue("The songs of the playlist were asked for", asked > 0)
        step("open a page over the playlist", act = {
            compose.runOnIdle { model.open(Release("7", "Artist", "", type = ReleaseType.ARTIST)) }
        }) { compose.onAllNodesWithTag("page-list").fetchSemanticsNodes().isNotEmpty() }
        step("go back to the playlist", act = { compose.runOnIdle { model.closeDetail() } }) {
            shown("Song $size")
        }
        assertEquals(
            "The songs are asked for once",
            asked,
            tidal.log.count { "playlists/long/items" in it }
        )
        step("play the last song", act = {
            compose.runOnIdle {
                model.play(model.state.value.detailTracks, size - 1, "Long playlist")
            }
        }) { model.state.value.playback.let { it.queue.size == size && it.index == size - 1 } }
        compose.runOnIdle {
            model.stopPlayback()
            model.closeDetail()
        }
    }

    private fun ids() = model.state.value.playback.queue.map { it.id }

    /**
     * A silent song of the usual length. The player loads the songs after a short one at once, and
     * the queue goes to Android again for each of them.
     */
    private fun silentSong(): File = File(app.filesDir, "long-list.wav").apply {
        val rate = 8_000
        val data = rate * 2 * SONG_SECONDS
        outputStream().buffered().use { out ->
            out.write(
                ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put(
                    "RIFF".toByteArray()
                ).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
                    .putShort(1).putShort(1).putInt(rate).putInt(
                        rate * 2
                    ).putShort(2).putShort(16).put("data".toByteArray()).putInt(data).array()
            )
            val second = ByteArray(rate * 2)
            repeat(SONG_SECONDS) { out.write(second) }
        }
    }

    @Test fun thePlayQueue() {
        // Every song has the address of a file, so that the one that plays does play.
        val file = silentSong()
        val songs = (1..size).map {
            Track(
                "local:long-$it",
                "Queued $it",
                "Scale Artist",
                "Scale Album",
                "album-8",
                durationMs = SONG_SECONDS * 1_000L,
                localUri = Uri.fromFile(file).toString()
            )
        }
        step("play a list", act = { compose.runOnIdle { model.play(songs) } }) {
            ids() == songs.map { it.id }
        }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.togglePlay() }
        step("open the queue", act = {
            compose.onNodeWithTag("mini-player").performClick()
            compose.onNodeWithText("Queue · $size").performClick()
        }) { shown("Queued 1") }
        step("scroll the queue to its end", act = {
            compose.onNodeWithTag("queue-list").performScrollToIndex(size - 1)
        }) { shown("Queued $size") }
        step("add a song", act = {
            compose.runOnIdle { model.queue(Track("700", "Added", "Scale Artist")) }
        }) { ids().getOrNull(1) == "700" }
        step("move the song to the end", act = { compose.runOnIdle { model.moveQueue(1, size) } }) {
            ids().last() == "700"
        }
        step("remove the song", act = { compose.runOnIdle { model.removeQueue(size) } }) {
            ids() == songs.map { it.id }
        }
        step("shuffle", act = { compose.runOnIdle { model.toggleShuffle() } }) {
            model.state.value.playback.shuffle && (size == 8 || ids() != songs.map { it.id })
        }
        assertEquals("No song is lost or doubled", songs.map { it.id }.toSet(), ids().toSet())
        assertEquals(size, ids().size)
        step("put the order back", act = { compose.runOnIdle { model.toggleShuffle() } }) {
            !model.state.value.playback.shuffle && ids() == songs.map { it.id }
        }
        step("empty the queue", act = {
            compose.runOnIdle { model.stopPlayback() }
        }) { ids().isEmpty() }
        file.delete()
    }
}
