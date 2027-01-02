package io.github.yyan115.opentune

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The lists of the library are read again as a whole after every change, such as each download. A
 * song that did not change keeps the names that it has ready for a search, so that a reading of a
 * large library does not make them all again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PreparedNamesStayTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val screens = ViewModelStore()
    private val download = Track("1", "Song One", "Artist", "Album", localUri = "file:///1.flac")
    private val file = Track("local:2", "Song Two", "Artist", localUri = "file:///2.flac")
    private val saved = Track("3", "Song Three", "Artist", "Album")
    private lateinit var model: MainViewModel

    @Before fun open() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        app.library.save(download)
        app.library.save(file)
        app.library.setFavorite(download, true)
        app.library.setFavorite(saved, true)
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        shows("the first lists") { it.local.size == 2 && it.favorites.size == 2 }
    }

    @After fun close() = screens.clear()

    private fun shows(what: String, seen: (AppState) -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + 30_000
        while (!seen(model.state.value)) {
            check(System.currentTimeMillis() < end) { "Not shown: $what" }
            main.idleFor(Duration.ofMillis(100))
            Thread.sleep(1)
        }
    }

    // Each list that a search compares and that a reading of the library makes anew.
    private val lists = listOf<Triple<String, String, (AppState) -> List<Track>>>(
        Triple("a download", download.id) { it.local },
        Triple("a file of the listener", file.id) { it.local },
        Triple("a saved download", download.id) { it.favorites },
        Triple("a saved song of the account", saved.id) { it.favorites }
    )

    private fun names() = lists.map { (_, id, list) ->
        list(model.state.value).first { it.id == id }.searchText
    }

    @Test fun aSongThatDidNotChangeKeepsItsPreparedNamesThroughTheNextReading() {
        val before = names()
        app.library.save(Track("local:4", "Song Four", "Artist", localUri = "file:///4.flac"))
        shows("the new file") { state -> state.local.any { it.id == "local:4" } }
        names().forEachIndexed { row, after -> assertSame(lists[row].first, before[row], after) }
    }

    @Test fun aSongThatChangedHasItsNewNames() {
        // The names are made before the change, so that the songs that are read hold old ones.
        val _ = names()
        app.library.save(download.copy(title = "Renamed"))
        app.library.save(saved.copy(title = "Renamed too"))
        shows("the new names") { state ->
            state.local.any { it.title == "Renamed" } &&
                state.favorites.any { it.title == "Renamed too" }
        }
        val after = names()
        assertTrue(after[0], after[0].startsWith("renamed\n"))
        assertTrue(after[2], after[2].startsWith("renamed\n"))
        assertTrue(after[3], after[3].startsWith("renamed too\n"))
    }
}
