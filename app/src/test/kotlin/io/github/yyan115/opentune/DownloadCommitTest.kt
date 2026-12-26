package io.github.yyan115.opentune

import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadFiles
import io.github.yyan115.opentune.data.UnsavedFiles
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The end of a download stores the song with its file, the record of the file and the leave from
 * the queue in one step of the library, and what a stop of the app leaves behind is removed when a
 * run starts. An error at a step is a trigger of the library database that fails the write of that
 * step, as a full storage does.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadCommitTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val song = Track("2500201", "Commit Song", "Commit Artist")
    private val other = Track("2500202", "Other Song", "Commit Artist")

    // The app looks for waiting downloads on a thread of its own when it starts, and it can see the
    // ones of the test. The jobs of this WorkManager wait for a network that never comes.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    private fun audioFile(name: String) = File(app.filesDir, "downloads/$name.flac").apply {
        parentFile?.mkdirs()
        writeText("audio")
    }

    private fun stored(file: File) = DownloadFiles.Stored(Uri.fromFile(file), "key:${file.name}")

    private fun saved(track: Track, file: DownloadFiles.Stored) =
        track.copy(localUri = file.uri.toString(), quality = "FLAC")

    private fun fail(trigger: String, on: String) = app.library.writableDatabase.execSQL(
        "CREATE TRIGGER $trigger BEFORE $on BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
    )

    private val wifiOnly get() = app.settings.state.value.downloadOnWifi

    @IgnorableReturnValue
    private fun queued(track: Track) = app.downloads.list.add(listOf(Download(track)))

    private fun assertUntouched(track: Track, file: DownloadFiles.Stored) {
        assertNull("The song is not saved", app.library.get(track.id))
        assertFalse("The file is not recorded", app.library.isDownloadFile(file.key))
        assertTrue("The song is still in the queue", app.downloads.list.waits(track.id))
    }

    // Fixes: Song shown as downloaded without its file after the storage ran full
    @Test fun anErrorWhenTheFileIsRecordedLeavesTheSongAsItWas() {
        val file = stored(audioFile("record"))
        queued(song)
        fail("probe", "INSERT ON download_files")
        assertThrows(SQLiteException::class.java) {
            app.downloads.saveFinished(saved(song, file), file)
        }
        assertUntouched(song, file)
    }

    // Fixes: Song shown as downloaded without its file after the storage ran full
    @Test fun anErrorWhenTheSongLeavesTheQueueLeavesTheSongAsItWas() {
        val file = stored(audioFile("queue"))
        queued(song)
        fail("probe", "DELETE ON download_queue")
        assertThrows(SQLiteException::class.java) {
            app.downloads.saveFinished(saved(song, file), file)
        }
        assertUntouched(song, file)
    }

    // Fixes: Song shown as downloaded without its file after the storage ran full
    @Test fun anErrorWhenTheSongIsSavedLeavesTheSongAsItWas() {
        val file = stored(audioFile("save"))
        queued(song)
        // A song that is new is inserted first and updated after that.
        fail("probe", "UPDATE ON tracks")
        assertThrows(SQLiteException::class.java) {
            app.downloads.saveFinished(saved(song, file), file)
        }
        assertUntouched(song, file)
    }

    @Test fun aFinishedDownloadIsSavedRecordedAndOutOfTheQueueTogether() {
        val file = stored(audioFile("whole"))
        queued(song)
        app.downloads.unsaved.add(UnsavedFiles.Entry(song.id, file.uri.toString()))
        app.downloads.saveFinished(saved(song, file), file)
        assertEquals(file.uri.toString(), app.library.get(song.id)?.localUri)
        assertTrue(app.library.isDownloadFile(file.key))
        assertFalse(app.downloads.list.waits(song.id))
        assertEquals(
            "Nothing is left to remove",
            emptyList<UnsavedFiles.Entry>(),
            app.downloads.unsaved.entries()
        )
    }

    // Fixes: Downloaded song listed twice after the app was stopped while saving it
    @Test fun aFileThatWasWrittenAndNotSavedIsRemovedWhenARunStarts() {
        // The app was stopped after the file was written and before the song was saved. The note
        // of the stopped run is the one that another instance wrote.
        val file = audioFile("unsaved")
        queued(song)
        UnsavedFiles(app).add(UnsavedFiles.Entry(song.id, Uri.fromFile(file).toString()))
        app.downloads.end(app.downloads.begin(wifiOnly))
        assertFalse("The file without a song is removed", file.exists())
        assertEquals(emptyList<UnsavedFiles.Entry>(), app.downloads.unsaved.entries())
        assertTrue("The song waits for its next download", app.downloads.list.waits(song.id))
    }

    // Fixes: Downloaded song listed twice after the app was stopped while saving it
    @Test fun aFileOfASavedSongStaysAndOnlyItsNoteGoes() {
        // The app was stopped after the song was saved and before the note was taken away.
        val file = stored(audioFile("kept"))
        app.library.saveDownload(saved(song, file), file.key)
        UnsavedFiles(app).add(UnsavedFiles.Entry(song.id, file.uri.toString()))
        app.downloads.end(app.downloads.begin(wifiOnly))
        assertTrue(
            "The file of a saved song is never removed",
            File(file.uri.path.orEmpty()).exists()
        )
        assertEquals(emptyList<UnsavedFiles.Entry>(), app.downloads.unsaved.entries())
        assertNotNull(app.library.get(song.id)?.localUri)
    }

    // Fixes: Downloaded song listed twice after the app was stopped while saving it
    @Test fun theNoteOfAFileThatIsNotRemovedStaysForTheNextStart() {
        // The app removes files of its own folders only, so this one stays.
        val file = File(app.cacheDir, "stays.flac").apply { writeText("audio") }
        val entry = UnsavedFiles.Entry(song.id, Uri.fromFile(file).toString())
        app.downloads.unsaved.add(entry)
        app.downloads.unsaved.discard(entry)
        assertTrue(file.exists())
        assertEquals(listOf(entry), app.downloads.unsaved.entries())
    }

    @Test fun aFileThatAndroidKeepsHiddenIsNoFinishedDownload() {
        // Android removes a file that stays hidden after a week, and the song with it.
        val storage = FakeStorage.install(app)
        storage.hides = true
        assertThrows(IOException::class.java) {
            runBlocking {
                val _ = app.downloadFiles.create(song.id, "Song.flac", "audio/flac") { it.write(1) }
            }
        }
        assertEquals("The file is removed", emptyList<String>(), storage.files().map { it.name })
        assertEquals(emptyList<UnsavedFiles.Entry>(), app.downloads.unsaved.entries())
    }

    @Test fun aFileThatThisRunIsSavingStaysUntilTheNextRun() {
        val file = audioFile("running")
        queued(song)
        val entry = UnsavedFiles.Entry(song.id, Uri.fromFile(file).toString())
        app.downloads.unsaved.add(entry)
        app.downloads.cleanUp()
        assertTrue("The file of the song that is being saved stays", file.exists())
        assertEquals(listOf(entry), app.downloads.unsaved.entries())
    }

    @Test fun aSongThatLosesItsFileLosesTheRecordOfTheFileWithIt() {
        val file = stored(audioFile("removed"))
        app.library.saveDownload(saved(song, file), file.key)
        fail("probe", "DELETE ON download_files")
        assertThrows(SQLiteException::class.java) { app.library.removeLocal(song.id) }
        assertNotNull("The song keeps its file", app.library.get(song.id)?.localUri)
        assertTrue(app.library.isDownloadFile(file.key))
    }
}
