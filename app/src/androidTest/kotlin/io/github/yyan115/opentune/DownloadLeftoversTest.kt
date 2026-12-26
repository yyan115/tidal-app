package io.github.yyan115.opentune

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.TestListenableWorkerBuilder
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadFiles
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.data.UnsavedFiles
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A stop of a download leaves no file without its song in the music folder of the device or in a
 * folder that the listener picked. The unit test DownloadStopTableTest stops a download at every
 * place. These tests hold what it assumes about the storage of Android against a real device.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadLeftoversTest {
    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val song = Track("2600101", "Left Song", "Left Artist")
    private val audio = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val picked get() = File(app.filesDir, "documents-test/left-test")
    private val tree: Uri
        get() = DocumentsContract.buildTreeDocumentUri(
            "${app.packageName}.testdocuments",
            "root/left-test"
        )

    /** The files that the music folder shows, by their address. */
    private fun visible(): Set<Uri> = app.contentResolver.query(
        audio,
        arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
        arrayOf("${DownloadFiles.FOLDER}/%"),
        null
    )!!.use { rows ->
        buildSet { while (rows.moveToNext()) add(Uri.withAppendedPath(audio, rows.getString(0))) }
    }
    private var before = emptySet<Uri>()

    @Before fun serveTheStream() {
        app.settings.update { it.copy(offline = false, downloadOnWifi = false) }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio += mapOf(
            "init.mp4" to segments.initialization,
            "seg1.m4s" to segments.first,
            "seg2.m4s" to segments.second
        )
        picked.mkdirs()
        before = visible()
    }

    @After fun removeTheFiles() {
        app.settings.update { it.copy(downloadFolder = "") }
        picked.deleteRecursively()
        (visible() - before).forEach { app.contentResolver.delete(it, null, null) }
    }

    /** One run of the job, which Android stops in the moment in which the file is whole. */
    private fun runAndStopAtTheLastByte() = runBlocking {
        app.downloads.list.add(listOf(Download(song)))
        val worker = TestListenableWorkerBuilder<DownloadWorker>(app).build()
        val job = launch(Dispatchers.IO, CoroutineStart.LAZY) { worker.doWork() }
        // An unconfined reader hears the percentage in the thread that writes the file.
        val watcher = launch(Dispatchers.Unconfined) {
            app.downloads.transfer.first { it?.percent == 100 }
            job.cancel()
        }
        job.join()
        assertTrue("The job was not stopped", job.isCancelled)
        watcher.cancel()
    }

    // Fixes: Song file left in the download folder by a stopped download
    @Test fun aStopWhenTheFileIsWholeLeavesNoFileWithoutItsSongInTheMusicFolder() {
        runAndStopAtTheLastByte()
        val file = app.library.get(song.id)?.localUri
        assertEquals(listOfNotNull(file?.let(Uri::parse)), (visible() - before).toList())
        assertEquals(emptyList<UnsavedFiles.Entry>(), app.downloads.unsaved.entries())
    }

    // Fixes: Song file left in the download folder by a stopped download
    @Test fun aStopWhenTheFileIsWholeLeavesNoFileWithoutItsSongInAPickedFolder() {
        app.settings.update { it.copy(downloadFolder = tree.toString()) }
        runAndStopAtTheLastByte()
        val saved = app.library.get(song.id)?.localUri != null
        assertEquals(if (saved) 1 else 0, picked.list()!!.size)
        assertEquals(emptyList<UnsavedFiles.Entry>(), app.downloads.unsaved.entries())
    }
}
