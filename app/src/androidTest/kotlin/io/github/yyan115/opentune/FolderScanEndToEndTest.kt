package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LocalFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scans a real folder tree through a document provider: nested folders, a cover picture, files that
 * are not audio, hidden folders, a storage that goes away and a file that is deleted. The provider
 * of the debug build serves a private folder.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FolderScanEndToEndTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val base get() = File(app.filesDir, "documents-test")
    private val authority get() = "${app.packageName}.testdocuments"
    private val tree get() = DocumentsContract.buildTreeDocumentUri(authority, "root")
    private lateinit var folder: LocalFolder

    @IgnorableReturnValue
    private fun flac(path: String) = File(base, path).also {
        it.parentFile!!.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> it.outputStream().use(input::copyTo) }
    }

    @Before fun buildTheTree() {
        base.deleteRecursively()
        flac("Album/01 Night Walk.flac")
        flac("Album/02 Second Walk.flac")
        flac("Other/Solo.flac")
        flac(".hidden/Secret.flac")
        File(base, "notes.txt").writeText("not audio")
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.CYAN)
        }.compress(Bitmap.CompressFormat.JPEG, 90, File(base, "Album/cover.jpg").outputStream())
        app.library.folders().forEach { app.library.removeFolder(it.id) }
        folder = app.library.addFolder(tree.toString(), "Test library")
    }

    @After fun removeTheTree() {
        // Also ends a scan that still runs, as the screen of the folders does.
        val _ = app.folders.remove(folder.id)
        app.library.localTracks().filter {
            it.localUri!!.contains(authority)
        }.forEach { app.library.removeLocal(it.id) }
        base.deleteRecursively()
    }

    private fun request() = app.folders.rescan(app.library.folders().first { it.id == folder.id })

    /**
     * A scan shows as running from the request on. It stores what it found and then clears its
     * state, or marks it as failed.
     */
    private fun waitForTheScan() {
        val end = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < end &&
            app.folders.scans.value[folder.id]?.running == true
        ) {
            Thread.sleep(20)
        }
        assertTrue("The scan did not finish", app.folders.scans.value[folder.id]?.running != true)
    }

    private fun scan() {
        request()
        waitForTheScan()
    }

    private fun tracks() = app.library.folderTrackIds(folder.id).mapNotNull(app.library::get)
    private fun fileName(track: Track) =
        DocumentsContract.getDocumentId(Uri.parse(track.localUri!!)).substringAfterLast('/')

    @Test fun aScanFindsNestedFilesWithTheirFormatAndCoverAndSkipsTheRest() {
        scan()
        val found = tracks()
        assertEquals(
            "Audio in nested folders only, without the hidden folder and the text file",
            setOf("01 Night Walk.flac", "02 Second Walk.flac", "Solo.flac"),
            found.map(::fileName).toSet()
        )
        assertTrue(found.all { it.quality!!.startsWith("FLAC · 24-bit · 96.0 kHz") })
        assertTrue(
            "The files of the album take its cover",
            found.filter { fileName(it).startsWith("0") }.all {
                it.artwork != null && File(Uri.parse(it.artwork).path!!).isFile
            }
        )
        assertNull(
            "A file in a folder without a cover has none",
            found.first { fileName(it) == "Solo.flac" }.artwork
        )
        assertEquals(3, app.library.folders().first { it.id == folder.id }.trackCount)
    }

    @Test fun aStorageThatGoesAwayKeepsTheFilesAndAFileThatIsDeletedLeaves() {
        scan()
        assertEquals(3, tracks().size)
        File(base, ".offline").writeText("")
        scan()
        assertEquals("The scan failed", true, app.folders.scans.value[folder.id]?.failed)
        assertEquals("A folder that cannot be read keeps its files", 3, tracks().size)
        File(base, ".offline").delete()
        File(base, "Album/02 Second Walk.flac").delete()
        scan()
        assertEquals(setOf("01 Night Walk.flac", "Solo.flac"), tracks().map(::fileName).toSet())
    }

    // Fixes: Folder scan skipped when requested as another scan ends
    @Test fun aScanThatIsRequestedAtTheMomentAnotherEndsRuns() {
        val running = AtomicBoolean(false)
        val requested = AtomicBoolean(false)
        val answered = CountDownLatch(1)
        // The watcher runs on the thread that changes the state, so its request is made at the
        // moment the state says that the first scan ended.
        val watcher = CoroutineScope(Dispatchers.Unconfined).launch {
            app.folders.scans.collect { scans ->
                if (scans[folder.id]?.running == true) {
                    running.set(true)
                } else if (running.get() && requested.compareAndSet(false, true)) {
                    flac("Other/Late.flac")
                    request()
                    answered.countDown()
                }
            }
        }
        try {
            request()
            assertTrue("The first scan did not end", answered.await(60, TimeUnit.SECONDS))
            waitForTheScan()
            assertTrue("The second scan did not run", tracks().any { fileName(it) == "Late.flac" })
        } finally {
            watcher.cancel()
        }
    }

    @Test fun theSameFileFoundByHandAndByTheFolderIsOneTrack() = runBlocking {
        scan()
        val scanned = tracks().first { fileName(it) == "01 Night Walk.flac" }
        val byHand = app.importer.import(
            DocumentsContract.buildDocumentUri(authority, "root/Album/01 Night Walk.flac"),
            direct = true
        )
        assertEquals(scanned.id, byHand.id)
        assertEquals(3, app.library.localTracks().count { it.localUri!!.contains(authority) })
        scan()
        assertEquals(
            "A file that was added by hand stays in the library with its folder gone",
            true,
            app.library.isDirect(scanned.id)
        )
        assertEquals(
            DocumentKey.of(scanned.localUri!!).let(app.library::sourceFor)?.trackId,
            scanned.id
        )
    }

    @Test fun aFileThatADownloadBecameIsNotAddedByAScan() {
        val document = DocumentsContract.buildDocumentUri(
            authority,
            "root/Album/01 Night Walk.flac"
        )
        app.library.saveDownload(
            Track("2001", "Night Walk", "Artist", localUri = document.toString()),
            DocumentKey.of(document.toString())
        )
        try {
            scan()
            assertEquals(
                setOf("02 Second Walk.flac", "Solo.flac"),
                tracks().map(::fileName).toSet()
            )
        } finally {
            app.library.removeDownloadFile("2001")
        }
    }

    /** A repair of the library can lose the song of a download and keep the record of its file. */
    @Test fun aDownloadWhoseSongIsGoneIsAddedByAScan() {
        val document = DocumentsContract.buildDocumentUri(
            authority,
            "root/Album/01 Night Walk.flac"
        )
        app.library.recordDownloadFile(DocumentKey.of(document.toString()), "2001")
        try {
            scan()
            assertEquals(
                setOf("01 Night Walk.flac", "02 Second Walk.flac", "Solo.flac"),
                tracks().map(::fileName).toSet()
            )
        } finally {
            app.library.removeDownloadFile("2001")
        }
    }
}
