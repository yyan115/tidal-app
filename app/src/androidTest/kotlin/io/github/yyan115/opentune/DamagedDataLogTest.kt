package io.github.yyan115.opentune

import android.content.ContentValues
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The debug log is shared in bug reports, so it holds no song title and no artist name. The message
 * of a JSON failure on Android quotes the text that it could not read. Here real messages of the
 * Android of the device, for damaged stored songs, a damaged cached list and an answer of a server
 * that is no JSON, are checked in the lines that the app writes.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DamagedDataLogTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val screen = createAndroidComposeRule<MainActivity>()
    private val app get() = screen.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val marker = "ZEBRAMARK"
    private var since = 0L

    @Before fun prepare() {
        screen.runOnIdle {
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    autoplay = false,
                    downloadSaved = false,
                    downloadPlayed = false
                )
            }
        }
        // The library loads by itself when the screen starts. That load ends before the test
        // writes into the cache.
        screen.waitUntil(30_000) {
            tidal.log.any { it.contains("playlistsAndFavoritePlaylists") } &&
                !model.state.value.syncing
        }
    }

    @After fun clean() {
        app.library.clearCache(tidal.userId)
        app.library.clearCache("shared")
    }

    private fun song(extra: String = "") =
        """{"id":"1","title":"$marker","artist":"Anna Artist"$extra}"""

    /** Damaged copies of a stored song, each of a kind that org.json reports in its own words. */
    private fun damaged(): List<String> {
        val whole = song()
        val title = whole.indexOf(marker)
        return listOf(
            whole.substring(0, whole.indexOf("\"artist\"") - 1),
            whole.dropLast(8),
            whole.substring(0, title + 4),
            """{"id":"1","title":""",
            song(""","tags":["$marker\""""),
            """{"id":"1","title":"$marker" "artist":"A"}""",
            """{"id":"1","title" "$marker","artist":"A"}""",
            """{"id":"1","title":"$marker","artist":#}""",
            """{"id":"1","title":"$marker\u12zz","artist":"A"}""",
            """{"id":"1","title":"$marker\u12""",
            """{"id":"1","title":"$marker""",
            """{"id":"1","artist":"$marker"}""",
            """{"id":"1","title":"$marker"}""",
            marker,
            """["$marker"]""",
            "",
            "/* $marker",
            """{"id":"1","title":"$marker","x":[1,2"""
        ) + whole.indices.step(7).map { whole.substring(0, it) }
    }

    private fun androidMessage(text: String): String? = try {
        JsonCodec.decodeTrack(JSONObject(text))
        null
    } catch (error: JSONException) {
        error.message
    }

    private fun lineSince(fault: Fault, from: Long) = app.faultLine(fault, from)

    // Fixes: Song title in the debug log for a damaged library entry
    @Test fun aDamagedSongOfTheLibraryLeavesNoSongTextInTheLog() {
        val name = "damaged-log.db"
        app.deleteDatabase(name)
        val store = LibraryStore(app, name)
        try {
            val texts = damaged().distinct()
            val unreadable = texts.filter { androidMessage(it) != null }
            assertTrue("Many texts fail to read, not ${unreadable.size}", unreadable.size >= 15)
            val quoting = unreadable.count { androidMessage(it)!!.contains(marker) }
            assertTrue("The messages of Android quote the text, not $quoting", quoting >= 8)
            unreadable.forEachIndexed { index, text ->
                store.writableDatabase.insert(
                    "tracks",
                    null,
                    ContentValues().apply {
                        put("id", "damaged-$index")
                        put("payload", text)
                    }
                )
                since = System.currentTimeMillis()
                store.get("damaged-$index")
                val line = lineSince(Fault.LIBRARY_UNREADABLE, since)
                assertFalse("The log quotes the stored song: $line", marker in line)
                assertTrue(line, "org.json.JSONException" in line)
            }
        } finally {
            store.close()
            app.deleteDatabase(name)
        }
    }

    // Fixes: Song title in the debug log for a damaged library entry
    @Test fun aDamagedCachedListLeavesNoSongTextInTheLog() {
        val lists = listOf("""["$marker"]""", "[" + song() + ",", "[$marker", song().dropLast(5))
        for (text in lists) {
            app.library.cache(tidal.userId, "favorites", text)
            since = System.currentTimeMillis()
            runBlocking { BrowseTree(app).children(BrowseTree.FAVORITES) }
            val line = lineSince(Fault.CACHE_UNREADABLE, since)
            assertFalse("The log quotes the cached list: $line", marker in line)
            assertTrue(
                line,
                detailOf(Fault.CACHE_UNREADABLE, line).startsWith("car favorites: ") &&
                    "JSONException" in line
            )
        }
    }

    // Fixes: Song title in the debug log for a damaged library entry
    @Test fun anAnswerThatIsNoJsonLeavesNoSongTextInTheLog() {
        for (body in listOf("<html>$marker</html>", song().dropLast(3), "[$marker")) {
            val server = MockWebServer()
            server.enqueue(MockResponse().setBody(body))
            server.start()
            try {
                since = System.currentTimeMillis()
                runBlocking { model.checkScrobbling(server.url("/").toString(), "token") }
                val line = lineSince(Fault.SCROBBLE_FAILED, since)
                assertFalse("The log quotes the answer: $line", marker in line)
                assertTrue(line, "JSONException" in line)
            } finally {
                server.shutdown()
            }
        }
    }
}
