package io.github.yyan115.opentune

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContentResolver

/**
 * The kept access of an app as Android holds it: for 512 files and folders at most, and when one
 * more is taken, the one that was taken longest ago goes. Taking one again makes it the newest.
 */
@Implements(ContentResolver::class)
class LimitedAccess : ShadowContentResolver() {
    @Implementation
    override fun takePersistableUriPermission(uri: Uri, modeFlags: Int) {
        super.takePersistableUriPermission(uri, modeFlags)
        val kept = persistedUriPermissions
        while (kept.size > 512) kept.removeAt(0)
    }
}

/** The access that the app keeps to the folders and files that the listener picked. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [LimitedAccess::class])
class KeptAccessTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val storage = FakeStorage.install(app)
    private val models = ViewModelStore()

    private val model: MainViewModel by lazy {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        MainViewModel(app).also {
            models.put("model", it)
            awaitTheMissingPlayer(it)
        }
    }

    @After fun close() = models.clear()

    private fun await(job: Job) {
        val end = System.nanoTime() + 60_000_000_000L
        while (!job.isCompleted) {
            assertTrue("The work of the screen has not ended", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun folder(name: String) =
        DocumentsContract.buildTreeDocumentUri("${app.packageName}.testdocuments", name)

    private fun kept(uri: Uri, write: Boolean = false) =
        app.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && (!write || it.isWritePermission)
        }

    private fun downloadIn(folder: Uri) = app.library.save(
        Track("230900", "Download", "Artist", localUri = "$folder/document/Download.flac")
    )

    @Test fun aSongThatIsStoredWhileTheScreenEndsKeepsItsAccess() {
        val song = storage.put("Late.wav", SongFiles.wav(16, 48_000, 480) { it })
        val reading = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        storage.beforeOpen = {
            reading.countDown()
            check(goOn.await(30, TimeUnit.SECONDS))
        }
        val adding = model.import(listOf(song))
        val end = System.nanoTime() + 60_000_000_000L
        while (reading.count > 0 && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        // The listener leaves the app for good while the file is read.
        models.clear()
        goOn.countDown()
        await(adding)
        assertTrue("The file was read", AppThreads.awaitFree(30_000))
        val listed = app.library.localTracks().map { it.localUri }
        assertEquals("A song in the library keeps its access", listed.isNotEmpty(), kept(song))
    }

    // Fixes: Downloads lost after removing a music folder that is also the download folder
    @Test fun removingAMusicFolderThatIsTheDownloadFolderKeepsTheDownloads() {
        await(model.setDownloadFolder(storage.tree))
        await(model.addDeviceFolder(storage.tree))
        downloadIn(storage.tree)
        await(model.removeDeviceFolder(app.library.folders().single().id))
        assertEquals(emptyList<Any>(), app.library.folders())
        assertTrue("The downloads cannot be read after a restart", kept(storage.tree, write = true))
    }

    // Fixes the kind (table): Downloads lost after removing a music folder that is also the download folder
    @Test fun aMusicFolderKeepsItsAccessWhileADownloadCanNeedIt() {
        data class Folder(val isTheDownloadFolder: Boolean, val holdsADownload: Boolean)
        for (row in listOf(true, false).flatMap { current ->
            listOf(true, false).map { Folder(current, it) }
        }) {
            val tree = folder("music-${row.isTheDownloadFolder}-${row.holdsADownload}")
            app.settings.update {
                it.copy(downloadFolder = if (row.isTheDownloadFolder) "$tree" else "")
            }
            app.contentResolver.takePersistableUriPermission(
                tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            val added = app.library.addFolder("$tree", "Music")
            app.library.removeLocal("230900")
            if (row.holdsADownload) downloadIn(tree)
            app.folders.remove(added.id)
            assertEquals(
                "$row",
                row.isTheDownloadFolder || row.holdsADownload,
                kept(tree)
            )
        }
    }

    // Fixes: Access to older files and folders lost after adding many files
    // Fixes the kind (table): Access to older files and folders lost after adding many files
    @Test fun addingManyFilesPushesNoFolderAndNoFileOut() {
        val downloads = folder("downloads")
        val music = folder("music")
        app.contentResolver.takePersistableUriPermission(
            music,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        await(model.setDownloadFolder(storage.tree))
        app.contentResolver.takePersistableUriPermission(
            downloads,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        val song = SongFiles.wav(16, 48_000, 480) { it }
        val files = (1..520).map { storage.put("Song $it.wav", song) }
        await(model.import(files.take(300)))
        await(model.import(files.drop(300)))
        for (tree in listOf(storage.tree, music, downloads)) {
            assertTrue("The folder $tree lost its access", kept(tree))
        }
        val added = app.library.localTracks()
        assertEquals("Eight places are left free beside the three folders", 501, added.size)
        val lost = added.filterNot { kept(Uri.parse(it.localUri)) }
        assertEquals("Songs whose access is gone", emptyList<String>(), lost.map { it.title })
    }

    // Fixes: Access to older files and folders lost after adding many files
    @Test fun aListenerAtTheLimitAlreadyLosesNoFolderWithTheNextOne() {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val music = folder("music")
        app.contentResolver.takePersistableUriPermission(music, read)
        // As an earlier version left it: as many grants as Android keeps, the folder the oldest.
        (1..511).forEach {
            val file = DocumentsContract.buildDocumentUri(storage.tree.authority, "root/$it.wav")
            app.contentResolver.takePersistableUriPermission(file, read)
        }
        val next = folder("more")
        await(model.addDeviceFolder(next))
        assertTrue("The folder lost its access", kept(music))
        assertTrue("The new folder has no access", kept(next))
    }

    // Fixes: Removed download back, or a newer one lost, after a song of the queue played
    @Test fun aQueuedCopyRemovesTheFileThatItsSongHasNow() {
        await(model.setDownloadFolder(storage.tree))
        val queued = Track("230901", "Download", "Artist", localUri = "${storage.tree}/document/x")
        val now = storage.put("New.flac", ByteArray(10))
        app.library.save(queued.copy(localUri = "$now"))
        await(model.removeLocal(queued))
        assertEquals(emptyList<String>(), storage.files().map { it.name })
    }

    // Fixes: Single files over the limit of Android left out without a word, or with a wrong reason
    // Fixes the kind (table): Single files over the limit of Android left out without a word, or with a wrong reason
    @Test fun theListenerIsToldThatSingleFilesDidNotFit() {
        val song = SongFiles.wav(16, 48_000, 480) { it }
        val inAFolder = storage.put("Folder/Kept.wav", song)
        val folder = app.library.addFolder(
            "${DocumentsContract.buildTreeDocumentUri(storage.tree.authority, "root/Folder")}",
            "Folder"
        )
        app.folders.rescan(folder)
        assertTrue(AppThreads.awaitFree(30_000))
        val files = (1..510).map { storage.put("Song $it.wav", song) }
        val noRoom = "Android keeps access to a limited number of single files. " +
            "Add their folder instead."
        data class Pick(val what: String, val files: List<Uri>, val said: String)
        val picks = listOf(
            Pick("all fit", files.take(500), "500 audio files added"),
            Pick("some fit", files.subList(500, 510), "4 audio files added. $noRoom"),
            Pick("none fits", files.takeLast(2), noRoom),
            Pick("one of a folder", listOf(inAFolder), app.getString(R.string.notify_already_local))
        )
        for (pick in picks) {
            await(model.import(pick.files))
            assertEquals(pick.what, pick.said, model.state.value.message)
        }
    }

    @Test fun aFileThatIsNotAddedGivesItsAccessBack() {
        val broken = storage.put("Broken.mka", ByteArray(4_000) { (it * 31).toByte() })
        await(model.import(listOf(broken)))
        assertTrue("The access to a file that is not in the library stays", !kept(broken))
        val song = storage.put("Song.wav", SongFiles.wav(16, 48_000, 480) { it })
        await(model.import(listOf(song)))
        await(model.import(listOf(song)))
        assertTrue("A file that was added again keeps its access", kept(song))
    }
}
