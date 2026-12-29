package io.github.yyan115.opentune

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BulkDownload
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenPages
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/** A song of the listener whose file is not on the device, such as one of a restored backup. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class MissingFileTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val models = ViewModelStore()
    private val missing = Track("local:missing:1", "Gone", "Artist")
    private val message = "This file cannot be read. It may have been moved, renamed or deleted."

    @After fun close() = models.clear()

    private fun model(): MainViewModel {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        return MainViewModel(app).also {
            models.put("model", it)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun answerOf(model: MainViewModel, action: MainViewModel.() -> Unit): String? {
        model.messageShown()
        model.action()
        shadowOf(Looper.getMainLooper()).idle()
        return model.state.value.message
    }

    @Test fun noQueueTakesASongWhoseFileIsMissing() {
        val model = model()
        assertEquals(message, answerOf(model) { play(listOf(missing)) })
        assertEquals(message, answerOf(model) { queue(missing) })
        assertEquals(message, answerOf(model) { queue(missing, next = true) })
    }

    @Test fun anOpenPlaylistGetsTheFileOfASongThatWaitedForIt() {
        val release = Release("local:mix", "Mix", "", type = ReleaseType.PLAYLIST)
        val other = Track("7", "Streamed", "Artist")
        val opened = OpenPages().open(release).change(release.id) {
            it.copy(tracks = listOf(missing, other))
        }
        val file = missing.copy(localUri = "content://files/1")
        assertEquals(listOf(file, other), opened.found(mapOf(file.id to file)).release?.tracks)
        assertEquals(opened, opened.found(emptyMap()))
    }

    @Test fun aDownloadOfAWholeListLeavesItOut() {
        val song = Track("7", "Streamed", "Artist")
        assertEquals(listOf(song), BulkDownload.pending(listOf(missing, song), true))
    }

    @Test fun aCarListsNoSongWhoseFileIsMissing() {
        val there = missing.copy(id = "local:there", title = "There", localUri = "content://f/1")
        val list = app.library.createPlaylist("Mix")
        app.library.save(there)
        listOf(missing, there).forEach { app.library.addToPlaylist(list.id, it) }
        val songs = runBlocking { BrowseTree(app).children("lp:${list.id}") }
        assertEquals(listOf("There"), songs.map { it.mediaMetadata.title.toString() })
    }

    /** Waits until the model has ended all that it was asked to do. */
    private fun finish(model: MainViewModel) {
        val work = ReflectionHelpers.getField<Any>(model, "work")
        val jobs = ReflectionHelpers.getField<Job>(work, "jobs")
        val end = System.nanoTime() + 30_000_000_000L
        do {
            assertTrue("The model has ended its work", System.nanoTime() < end)
            Thread.sleep(1)
            shadowOf(Looper.getMainLooper()).idle()
        } while (!jobs.children.none())
    }

    // A download of a song of TIDAL without a login asks for one, so a message tells that a song
    // was taken for a download.
    @Test fun aDownloadOfAWholeListTakesNoSongWhoseFileIsMissing() {
        val model = model()
        finish(model)
        model.messageShown()
        model.downloadAll(listOf(missing, missing.copy(id = "local:missing:2")))
        finish(model)
        assertNull(model.state.value.message)
        model.downloadAll(listOf(missing, Track("7", "Streamed", "Artist")))
        finish(model)
        assertEquals(app.getString(R.string.notify_download_sign_in), model.state.value.message)
    }

    @Test fun aFileThatIsThereIsNotMissing() {
        val there = missing.copy(localUri = "content://files/1")
        val model = model()
        assertNull(answerOf(model) { queue(Track("7", "Streamed", "Artist")) })
        assertEquals(false, there.isMissingFile)
    }
}
