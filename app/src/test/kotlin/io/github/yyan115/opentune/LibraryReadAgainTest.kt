package io.github.yyan115.opentune

import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.ListStatus
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.statusOfPlaylists
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** A library that cannot be read for a while is not shown as an empty one. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LibraryReadAgainTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val screens = ViewModelStore()

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        PLAYER_SERVICES.forEach { shadowOf(app).declareActionUnbindable(it) }
    }

    @After fun close() = screens.clear()

    private fun opened(): MainViewModel {
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        return ViewModelProvider(screens, factory)[MainViewModel::class.java]
    }

    /** Ends what was begun in the background. */
    private fun settle() = repeat(2) {
        assertTrue("The background", AppThreads.awaitFree(LIMIT_SECONDS * 1_000L))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aFailedReadingAtTheStartIsSaidAndDoneAgain() {
        val mix = app.library.createPlaylist("Mix")
        app.library.addToPlaylist(mix.id, Track("7", "Song", "Artist"))
        hideLibrary(app.library, true)
        val model = opened()
        val said = mutableSetOf<String>()
        runUntil("the first reading ends") {
            model.state.value.message?.let(said::add)
            model.state.value.library.read
        }
        settle()
        model.state.value.message?.let(said::add)
        assertTrue("$said", app.getString(R.string.error_generic) in said)
        assertNotEquals(ListStatus.Known, model.state.value.statusOfPlaylists())
        assertFalse("The queue was not read", model.state.value.downloads.read)
        hideLibrary(app.library, false)
        runUntil("the lists") {
            val state = model.state.value
            state.localPlaylists.size == 1 && state.statusOfPlaylists() == ListStatus.Known &&
                state.downloads.read
        }
    }

    @Test fun theListenerIsStillToBeToldOfTheDamageAfterAnAppThatEndedUnseen() {
        val mix = app.library.createPlaylist("Mix")
        app.library.addToPlaylist(mix.id, Track("7", "Song", "Artist"))
        DamagedLibraries.damage(app.library, "playlists")
        val model = opened()
        runUntil("the playlists of the repaired library") {
            model.state.value.localPlaylists.isNotEmpty()
        }
        settle()
        // No screen showed the message yet.
        assertTrue("The app still has to tell", app.library.damaged)
        model.messageShown()
        runUntil("the note is gone") { !app.library.damaged }
    }
}
