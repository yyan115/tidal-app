package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every fault of a request to TIDAL, caused by a fake TIDAL that refuses the request, and the line
 * that the app writes for it. The line names what failed, so that a report of a listener names the
 * request that TIDAL refused.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TidalFaultsTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val screen = createAndroidComposeRule<MainActivity>()
    private val app get() = screen.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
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
        // refuses anything.
        screen.waitUntil(30_000) {
            tidal.log.any { it.contains("playlistsAndFavoritePlaylists") } &&
                !model.state.value.syncing && model.state.value.playback.known
        }
        since = System.currentTimeMillis()
    }

    @After fun clean() {
        tidal.refuse = null
        screen.runOnIdle {
            model.stopPlayback()
            model.settings { it.copy(autoplay = true) }
        }
        app.library.clearCache(tidal.userId)
        app.library.clearCache("shared")
    }

    /**
     * A song of TIDAL that was downloaded, so that it plays to its end from the device and the rest
     * is asked of TIDAL.
     */
    private fun downloaded(id: String, title: String): Track {
        val file = java.io.File(app.filesDir, "fault-$id.flac")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open(
            "usb-dac-16-44.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        return Track(
            id,
            title,
            "Fault Artist",
            localUri = android.net.Uri.fromFile(file).toString(),
            durationMs = 3_000
        ).also(app.library::save)
    }

    private fun line(fault: Fault) = detailOf(fault, app.faultLine(fault, since))

    @Test fun aSearchThatTidalRefusesIsWritten() {
        tidal.refuse = "search" to 500
        val found = runBlocking { model.searchTracks("night") }
        assertTrue("A refused search finds nothing", found.songs.isEmpty())
        assertTrue("The sheet can say why", !found.error.isNullOrBlank())
        val line = line(Fault.SEARCH_FAILED)
        assertTrue(line, line.startsWith("songs to add: ") && line.contains("500"))
    }

    @Test fun aPlaylistThatTidalRefusesIsWritten() {
        tidal.refuse = "playlists/refused" to 503
        screen.runOnIdle {
            model.open(Release("refused", "Refused", "", type = ReleaseType.PLAYLIST))
        }
        val line = line(Fault.DETAIL_LOAD_FAILED)
        assertTrue(line, line.startsWith("playlist: ") && line.contains("503"))
    }

    @Test fun aLookForChangesThatTidalRefusesIsWritten() {
        tidal.refuse = "favorites" to 500
        screen.runOnIdle { model.checkLibrary() }
        val line = line(Fault.LIBRARY_SYNC_FAILED)
        assertTrue(line, line.startsWith("change check: "))
    }

    @Test fun aLibraryLoadThatTidalRefusesIsWritten() {
        tidal.refuse = "playlistsAndFavoritePlaylists" to 500
        screen.runOnIdle { model.sync() }
        val line = line(Fault.LIBRARY_LOAD_FAILED)
        assertTrue(line, line.contains("500"))
    }

    @Test fun aPageThatTidalRefusesIsWritten() {
        tidal.refuse = "pages/explore" to 500
        val pages = ViewModelProvider(screen.activity)[PagesViewModel::class.java]
        screen.runOnIdle { pages.load(PageRoute.Explore, force = true) }
        // The page of the start can fail in the same moment for another reason.
        val fault = Fault.PAGE_LOAD_FAILED
        val line = detailOf(fault, app.faultLine(fault, since) { "pages/explore" in it })
        assertTrue(line, line.startsWith("pages/explore: "))
    }

    @Test fun aCarListThatTidalRefusesIsWrittenAndShowsEmpty() {
        tidal.refuse = "playlists/car-list" to 500
        val items = runBlocking { BrowseTree(app).children("playlist:car-list") }
        assertTrue("The car shows an empty list", items.isEmpty())
        val line = line(Fault.CAR_BROWSE_FAILED)
        assertTrue(line, line.startsWith("playlist: "))
    }

    @Test fun aCachedListThatCannotBeReadIsWritten() {
        app.library.cache(tidal.userId, "favorites", "this is no list")
        runBlocking { BrowseTree(app).children(BrowseTree.FAVORITES) }
        val line = line(Fault.CACHE_UNREADABLE)
        assertTrue(line, line.startsWith("car favorites: ") && line.contains("JSONException"))
    }

    @Test fun aSaveThatTidalRefusesIsWritten() {
        tidal.refuse = "favorites/albums" to 500
        screen.runOnIdle { model.favoriteAlbum(Release("5", "Album 5", "Artist 5")) }
        val line = line(Fault.TIDAL_ACTION_FAILED)
        assertTrue(line, line.contains("500"))
    }

    @Test fun aSongThatTidalDoesNotAddToAPlaylistIsWritten() {
        tidal.refuse = "playlists/mine" to 500
        screen.runOnIdle {
            model.addToPlaylist(
                Release("mine", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = tidal.userId),
                Track("5", "Song 5", "Artist 5")
            )
        }
        val line = line(Fault.PLAYLIST_SAVE_FAILED)
        assertTrue(line, line.startsWith("song not added: "))
    }

    @Test fun aStreamWhoseFilesAreMissingIsWrittenAsALoadFault() {
        // TIDAL describes the stream, and the server of its files answers that they are not there.
        tidal.manifest = FlacSegments().manifest(tidal.audioAddress)
        screen.runOnIdle {
            model.play(
                listOf(Track("2200404", "Missing Walk", "Missing Artist", durationMs = 2_000)),
                0,
                "",
                shuffle = false
            )
        }
        val line = line(Fault.LOAD_FAILED)
        assertTrue(line, line.startsWith("from localhost: ") && line.contains("Response code: 404"))
        val entry = app.debugLog.entries().last {
            it.at >= since && it.text.startsWith(Fault.LOAD_FAILED.text)
        }
        assertTrue("The line belongs to its song", entry.song?.id == "2200404")
    }

    @Test fun lyricsThatTidalRefusesAreWrittenForTheirSong() {
        val song = downloaded("2200402", "Lyrics Walk")
        screen.runOnIdle { model.play(listOf(song), 0, "", shuffle = false) }
        screen.waitUntil(20_000) { model.state.value.playback.track?.id == song.id }
        tidal.refuse = "lyrics" to 500
        screen.runOnIdle { model.loadLyrics() }
        val line = line(Fault.LYRICS_FAILED)
        assertTrue(line, line.contains("500"))
        val entry = app.debugLog.entries().last {
            it.at >= since && it.text.startsWith(Fault.LYRICS_FAILED.text)
        }
        assertTrue("The line belongs to its song", entry.song?.id == song.id)
    }

    @Test fun autoplayThatTidalRefusesIsWrittenAtTheEndOfTheQueue() {
        val song = downloaded("2200403", "Autoplay Walk")
        screen.runOnIdle { model.settings { it.copy(autoplay = true) } }
        tidal.refuse = "radio" to 500
        screen.runOnIdle { model.play(listOf(song), 0, "", shuffle = false) }
        val line = line(Fault.AUTOPLAY_FAILED)
        assertTrue(line, line.contains("500"))
    }
}
