package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A song of the phone whose file is gone stays in the play queue, and the library does not take it
 * again. A playlist that it is added to does not get it, and the listener is told so.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class GoneSongPlaylistTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val library get() = app.library

    private fun model(): MainViewModel {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        return MainViewModel(app).also(::awaitTheMissingPlayer)
    }

    private fun await(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!done() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    @Test fun aSongWhoseFileIsGoneIsNotCalledAdded() {
        val model = model()
        // A test before this one may have left its playlists in the library.
        library.playlists().forEach { library.deletePlaylist(it.id) }
        // As the queue still holds it after a scan took it out of the library.
        val gone = Track("local:gone", "Gone", "Artist", localUri = "content://phone/gone.wav")
        val mix = library.createPlaylist("Mix")
        val page = Release(mix.id, mix.title, "", null, type = ReleaseType.PLAYLIST)
        val ways = listOf<Pair<String, () -> Job>>(
            "a playlist in the menu" to { model.addToPlaylist(mix, gone) },
            "a playlist from its page" to { model.addToPlaylist(page, gone) },
            "a new playlist" to { model.createPlaylist("New", gone) }
        )
        val told = ways.map { (way, add) ->
            model.messageShown()
            val job = add()
            await { job.isCompleted && model.state.value.message != null }
            way to model.state.value.message
        }
        val missing = app.getString(R.string.error_track_missing)
        assertEquals(ways.map { it.first to missing }, told)
        assertEquals("Playlists", listOf("Mix"), library.playlists().map { it.title })
        assertEquals(emptyList<Track>(), library.playlistTracks(mix.id))
    }
}
