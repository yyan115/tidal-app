package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The access to the folders and files that the listener picked. A new start of the screens ends
 * every access that the app did not keep.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PickedAccessTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val resolver get() = app.contentResolver
    private val stamp = System.nanoTime()
    private lateinit var scenario: ActivityScenario<MainActivity>

    // The oldest download is looked at last, and its file is gone for sure. When it has left the
    // library, the start of the app has looked at every download.
    private val gone = Track(
        "2800009",
        "Gone",
        "Artist",
        localUri = "file:///sdcard/Music/OpenTune/gone-for-good.flac",
        addedAt = 1L
    )

    private val model: MainViewModel
        get() {
            var found: MainViewModel? = null
            scenario.onActivity { found = ViewModelProvider(it)[MainViewModel::class.java] }
            return checkNotNull(found)
        }

    @Before fun open() {
        app.settings.update { it.copy(welcomeDone = true) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun close() {
        scenario.close()
        for (kept in resolver.persistedUriPermissions) {
            val read = if (kept.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
            val write = if (kept.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
            resolver.releasePersistableUriPermission(kept.uri, read or write)
        }
    }

    private fun await(job: Job) = runBlocking { withTimeout(120_000) { job.join() } }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited for $what" }
            Thread.sleep(50)
        }
    }

    /** Closes the screens, which ends every access that the app did not keep, and opens them. */
    private fun newStart() {
        app.library.save(gone)
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val _ = model
        waitFor("the check of the downloads") { app.library.get(gone.id)?.onDevice == false }
    }

    private fun addMusic(folder: Uri) {
        await(model.addDeviceFolder(folder))
        waitFor("the scan") { app.folders.scans.value.isEmpty() }
    }

    private fun setDownloads(folder: Uri) {
        await(model.setDownloadFolder(folder))
        assertEquals(folder.toString(), app.settings.state.value.downloadFolder)
    }

    private fun removeMusic(folder: Uri) {
        val music = app.library.folders().single { it.uri == folder.toString() }
        await(model.removeDeviceFolder(music.id))
    }

    /** A file in [folder], as a download leaves one. */
    private fun fileIn(folder: Uri, name: String): Uri {
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            folder,
            DocumentsContract.getTreeDocumentId(folder)
        )
        val file = checkNotNull(
            DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
        )
        checkNotNull(resolver.openOutputStream(file)).use { it.write(name.toByteArray()) }
        return file
    }

    private fun downloaded(id: String, file: Uri) {
        app.library.save(Track(id, "Download $id", "Artist", localUri = file.toString()))
    }

    // What Android keeps over a restart of the phone. Until then it goes on to answer for an access
    // that was given back.
    private fun keptToRead(folder: Uri) =
        resolver.persistedUriPermissions.any { it.uri == folder && it.isReadPermission }

    // Fixes: Downloads lost after removing a music folder that is also the download folder
    @Test fun removingAMusicFolderThatIsTheDownloadFolderKeepsTheDownloads() {
        val picker = OutsidePicker(scenario)
        val folder = picker.folder("both-$stamp", songs = 1)
        setDownloads(folder)
        addMusic(folder)
        val file = fileIn(folder, "Download.flac")
        downloaded("2800001", file)
        removeMusic(folder)
        newStart()
        assertEquals("The download left the library", "$file", app.library.get("2800001")?.localUri)
        assertTrue("The downloads cannot be read after a restart", keptToRead(folder))
        assertTrue("No new download fits", app.downloadFiles.readable(fileIn(folder, "Next.flac")))
    }

    // Fixes the kind (table): Downloads lost after removing a music folder that is also the download folder
    @Test fun aMusicFolderKeepsItsAccessWhileADownloadCanNeedIt() {
        val picker = OutsidePicker(scenario)
        for (holdsADownload in listOf(true, false)) {
            val folder = picker.folder("earlier-$holdsADownload-$stamp", songs = 1)
            setDownloads(folder)
            val file = if (holdsADownload) fileIn(folder, "Download.flac") else null
            file?.let { downloaded("2800002", it) }
            setDownloads(picker.folder("later-$holdsADownload-$stamp"))
            addMusic(folder)
            removeMusic(folder)
            assertEquals(
                "Read access of a folder with a download $holdsADownload",
                holdsADownload,
                keptToRead(folder)
            )
        }
    }

    // Fixes: Access to older files and folders lost after adding many files
    @Test fun addingMoreFilesThanAndroidKeepsAccessToLosesNoFolder() {
        val picker = OutsidePicker(scenario)
        val music = picker.folder("music-$stamp", songs = 2)
        val downloads = picker.folder("downloads-$stamp")
        addMusic(music)
        setDownloads(downloads)
        val limit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 512 else 128
        val files = picker.files(limit + 8)
        await(model.import(files))
        newStart()
        val kept = resolver.persistedUriPermissions
        assertTrue("The music folder lost its access", keptToRead(music))
        assertTrue(
            "The download folder lost its access",
            kept.any { it.uri == downloads && it.isReadPermission && it.isWritePermission }
        )
        val added = app.library.localTracks().filter { it.isFile }
        assertTrue("Only ${added.size} files were added", added.size > limit - 20)
        val lost = added.filterNot { app.downloadFiles.readable(Uri.parse(it.localUri)) }
        assertEquals(
            "Songs that cannot be opened any more",
            emptyList<String>(),
            lost.map {
                it.title
            }
        )
        assertTrue(app.downloadFiles.folderReady())
    }
}
