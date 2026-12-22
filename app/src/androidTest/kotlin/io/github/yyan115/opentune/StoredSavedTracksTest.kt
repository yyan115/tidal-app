package io.github.yyan115.opentune

import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The saved tracks of an account are kept on the device, so that they show at the next start before
 * TIDAL answers. Android stops an app that reads more than two megabytes of a database in one go,
 * and the list of some thousand saved tracks is longer.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class StoredSavedTracksTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val tidal = FakeTidal()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    /**
     * Titles of signs that take one to four bytes, so that the parts of a long list end in the
     * middle of any of them.
     */
    private val songs = List(10_000) {
        Track(
            "55$it",
            "Ночь 夜 🌙 $it",
            "Artist $it",
            "Album",
            "7",
            artwork = "https://example.com/$it.jpg",
            durationMs = 200_000,
            addedAt = 5
        )
    }

    /** Another test of the fake account may have left its lists. */
    @Before @After
    fun clear() {
        app.library.clearCache(tidal.userId)
    }

    @Test fun aListOfAnyLengthIsReadAsItWasWritten() {
        assertNull(app.library.cache(tidal.userId, "favorites"))
        for (count in listOf(0, 1, 500, 10_000)) {
            val text = JsonCodec.encodeTracks(songs.take(count))
            app.library.cache(tidal.userId, "favorites", text)
            assertTrue(
                "$count songs come back as they were written",
                text == app.library.cache(tidal.userId, "favorites")
            )
        }
        app.library.cache(tidal.userId, "empty", "")
        assertEquals("", app.library.cache(tidal.userId, "empty"))
    }

    // Fixes: Crash at the start of the app with thousands of saved tracks
    @Test fun theAppStartsWithTenThousandSavedTracks() {
        app.library.cache(tidal.userId, "favorites", JsonCodec.encodeTracks(songs))
        // The service gives no answer, so the list on the screen is the stored one.
        tidal.refuse = "users/" to 503
        app.settings.update { it.copy(welcomeDone = true, setupPending = false, offline = false) }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            val end = System.currentTimeMillis() + 20_000
            var shown = 0
            while (shown != songs.size && System.currentTimeMillis() < end) {
                screen.onActivity {
                    shown =
                        ViewModelProvider(it)[MainViewModel::class.java].state.value.favorites.size
                }
                Thread.sleep(100)
            }
            assertEquals(songs.size, shown)
        }
    }
}
