package io.github.yyan115.opentune

import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.data.DownloadFolderUnavailableException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * New downloads go to the folder that the listener picked, and the downloads that exist stay where
 * they are and keep working.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadFolderTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val audio get() = InstrumentationRegistry.getInstrumentation().context.assets.open(
        "night-walk.flac"
    ).use { it.readBytes() }
    private val authority get() = "${app.packageName}.testdocuments"
    private val directory get() = java.io.File(app.filesDir, "documents-test/download-test")
    private val tree: Uri get() = DocumentsContract.buildTreeDocumentUri(
        authority,
        "root/download-test"
    )

    // A stop of the whole app, which no handler of the download can answer.
    private class Stopped : Error()

    private fun namesInTheFolder() = app.contentResolver.query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, "root/download-test"),
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null,
        null,
        null
    )!!.use { cursor ->
        generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }.toSet()
    }

    @Before fun useTheTestStorage() {
        directory.mkdirs()
        app.settings.update { it.copy(downloadFolder = tree.toString()) }
    }

    @After fun backToTheDefaultFolder() {
        app.settings.update { it.copy(downloadFolder = "") }
        directory.deleteRecursively()
    }

    @Test fun theTestStorageCanHoldFiles() {
        assertTrue(app.downloadFiles.usable(tree))
    }

    @Test fun aFileIsWrittenToThePickedFolderReadBackAndRemoved() = runBlocking {
        val bytes = audio
        val stored = app.downloadFiles.create(
            "2600190",
            "OpenTune folder test - Night Walk.flac",
            "audio/flac"
        ) { it.write(bytes) }
        try {
            assertEquals("The file is in the picked folder", authority, stored.uri.authority)
            assertTrue(app.downloadFiles.readable(stored.uri))
            assertArrayEquals(
                bytes,
                app.contentResolver.openInputStream(stored.uri)!!.use { it.readBytes() }
            )
            assertEquals(
                "The key is the key that a scan of the folder gives",
                DocumentKey.of(stored.uri.toString()),
                stored.key
            )
            assertTrue(
                stored.key.startsWith(
                    "$authority|root/download-test/OpenTune folder test - Night Walk"
                )
            )
        } finally {
            assertTrue(app.downloadFiles.delete(stored.uri))
        }
        assertFalse("The file is gone", app.downloadFiles.readable(stored.uri))
    }

    @Test fun aFailedWriteLeavesNoFileInThePickedFolder() = runBlocking {
        val name = "OpenTune folder test - Failed.flac"
        try {
            val _ = app.downloadFiles.create("2600190", name, "audio/flac") {
                it.write(1)
                throw java.io.IOException("The write failed")
            }
            fail("The failure was swallowed")
        } catch (_: java.io.IOException) { }
        val children = app.contentResolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, "root/download-test"),
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )!!.use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }.toList()
        }
        assertFalse(
            "A file of the failed write is left: $children",
            children.any { it.startsWith("OpenTune folder test - Failed") }
        )
    }

    // Fixes: Cut song file left in a picked folder after an interrupted download
    @Test fun aFileHasTheNameOfTheSongOnlyWhenItIsWhole() = runBlocking {
        val name = "OpenTune folder test - Held.flac"
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val download = async(Dispatchers.IO) {
            app.downloadFiles.create("2600190", name, "audio/flac") {
                it.write(1)
                started.complete(Unit)
                release.await()
                it.write(2)
            }
        }
        started.await()
        val during = namesInTheFolder()
        release.complete(Unit)
        val stored = download.await()
        try {
            assertFalse("A cut file has the name of the song: $during", name in during)
            assertEquals("The file is the only one in the folder", 1, during.size)
            assertEquals(
                "The finished file has the name of the song",
                setOf(name),
                namesInTheFolder()
            )
            assertArrayEquals(
                byteArrayOf(1, 2),
                app.contentResolver.openInputStream(stored.uri)!!.use { it.readBytes() }
            )
            assertEquals(DocumentKey.of(stored.uri.toString()), stored.key)
        } finally {
            val _ = app.downloadFiles.delete(stored.uri)
        }
    }

    // Fixes: Cut song file left in a picked folder after an interrupted download
    @Test fun aCutFileIsRemovedByTheNextDownloadAndNoFileOfTheListenerIsTouched() = runBlocking {
        val own = java.io.File(directory, "Own song.flac").apply { writeBytes(byteArrayOf(9)) }
        val alike = java.io.File(directory, ".opentune-not-ours.part").apply {
            writeBytes(byteArrayOf(8))
        }
        val cut = "OpenTune folder test - Cut.flac"
        try {
            val _ = app.downloadFiles.create("2600190", cut, "audio/flac") {
                it.write(1)
                throw Stopped()
            }
            fail("The stop was swallowed")
        } catch (_: Stopped) { }
        val afterTheStop = namesInTheFolder()
        assertFalse("A cut file has the name of a song: $afterTheStop", cut in afterTheStop)
        val next = app.downloadFiles.create(
            "2600190",
            "OpenTune folder test - Next.flac",
            "audio/flac"
        ) {
            it.write(2)
        }
        try {
            assertEquals(
                "Only the cut file was removed",
                setOf(
                    "Own song.flac",
                    ".opentune-not-ours.part",
                    "OpenTune folder test - Next.flac"
                ),
                namesInTheFolder()
            )
            assertArrayEquals(byteArrayOf(9), own.readBytes())
            assertArrayEquals(byteArrayOf(8), alike.readBytes())
        } finally {
            val _ = app.downloadFiles.delete(next.uri)
        }
    }

    @Test fun twoFilesWithTheSameNameBothStay() = runBlocking {
        val first = app.downloadFiles.create(
            "2600190",
            "OpenTune folder test - Twin.flac",
            "audio/flac"
        ) {
            it.write(1)
        }
        val second = app.downloadFiles.create(
            "2600190",
            "OpenTune folder test - Twin.flac",
            "audio/flac"
        ) {
            it.write(2)
        }
        try {
            assertTrue("The second file has its own key", first.key != second.key)
            assertTrue(
                app.downloadFiles.readable(first.uri) && app.downloadFiles.readable(second.uri)
            )
        } finally {
            val _ = app.downloadFiles.delete(first.uri)
            val _ = app.downloadFiles.delete(second.uri)
        }
    }

    @Test fun downloadsThatExistKeepWorkingAfterTheFolderChanges() = runBlocking {
        app.settings.update { it.copy(downloadFolder = "") }
        val old = app.downloadFiles.create(
            "2600190",
            "OpenTune folder test - Old.flac",
            "audio/flac"
        ) {
            it.write(7)
        }
        app.settings.update { it.copy(downloadFolder = tree.toString()) }
        val new = app.downloadFiles.create(
            "2600190",
            "OpenTune folder test - New.flac",
            "audio/flac"
        ) {
            it.write(8)
        }
        try {
            assertTrue(
                "The old download is still where it was",
                old.uri.authority == "media" || old.key.startsWith(
                    "com.android.externalstorage.documents|primary:Music/OpenTune/"
                )
            )
            assertTrue("The old download can still be read", app.downloadFiles.readable(old.uri))
            assertTrue("The new download can be read", app.downloadFiles.readable(new.uri))
            assertEquals(authority, new.uri.authority)
        } finally {
            val _ = app.downloadFiles.delete(old.uri)
            val _ = app.downloadFiles.delete(new.uri)
        }
        assertFalse(app.downloadFiles.readable(old.uri))
        assertFalse(app.downloadFiles.readable(new.uri))
    }

    @Test fun aFolderThatIsGoneStopsTheDownloadWithAClearReason() = runBlocking {
        app.settings.update { it.copy(downloadFolder = "content://$authority/tree/missing") }
        try {
            val _ = app.downloadFiles.create(
                "2600190",
                "OpenTune folder test - Nowhere.flac",
                "audio/flac"
            ) {
                it.write(1)
            }
            fail("A file was written to a folder that is gone")
        } catch (_: DownloadFolderUnavailableException) { }
        assertEquals(
            "folder",
            io.github.yyan115.opentune.downloadErrorCode(DownloadFolderUnavailableException())
        )
        assertEquals(
            "The download folder is not available. Choose another folder in Settings.",
            app.downloadErrorText("folder")
        )
        assertFalse(app.downloadFiles.usable(Uri.parse("content://$authority/tree/missing")))
    }
}
