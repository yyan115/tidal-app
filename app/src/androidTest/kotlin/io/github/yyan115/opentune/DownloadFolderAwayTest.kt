package io.github.yyan115.opentune

import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The downloads wait while the folder that the listener picked is away, as on a memory card that
 * was taken out. Nothing is fetched for a folder that is not there. The provider of the tests
 * stands for the card, and a file named .offline takes it out. The downloads run in the real
 * WorkManager against a fake TIDAL.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadFolderAwayTest {
    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val list get() = app.downloads.list
    private val storage get() = File(app.filesDir, "documents-test")
    private val folder get() = File(storage, "away-test")
    private val card get() = File(storage, ".offline")
    private val songs = (1..3).map { Track("294000$it", "Away $it", "Queue Artist") }

    @Before fun takeTheCardOut() {
        folder.mkdirs()
        card.writeText("")
        val tree = DocumentsContract.buildTreeDocumentUri(
            "${app.packageName}.testdocuments",
            "root/away-test"
        )
        app.settings.update {
            it.copy(offline = false, downloadOnWifi = false, downloadFolder = "$tree")
        }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio += mapOf(
            "init.mp4" to segments.initialization,
            "seg1.m4s" to segments.first,
            "seg2.m4s" to segments.second
        )
        app.downloads.add(songs)
        until("the queue stands still") {
            list.held() && app.downloads.transfer.value == null
        }
        assertEquals(
            "Every song waits, and the first one says why",
            songs.map { Download(it, error = if (it == songs[0]) "folder" else null) },
            list.rows(0, 10)
        )
        assertEquals("Nothing was asked for", emptyList<String>(), tidal.log.toList())
    }

    @After fun removeTheFiles() {
        card.delete()
        songs.forEach { song ->
            app.library.get(song.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
        }
        folder.deleteRecursively()
    }

    private fun until(what: String, seconds: Int = 60, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError(
                    "After $seconds s: $what. ${list.rows(0, 9).map { it.error to it.failed }}"
                )
            }
            Thread.sleep(20)
        }
    }

    private fun assertEverySongArrives() {
        until("every song is saved") { list.waiting() == 0 }
        assertTrue(songs.all { app.library.get(it.id)?.onDevice == true })
        assertEquals("No song failed", 0, list.failed())
    }

    // Fixes: Songs fetched from TIDAL and thrown away while the download folder is missing
    @Test fun theDownloadsGoOnByThemselvesWhenTheCardIsBack() {
        card.delete()
        assertEverySongArrives()
        assertEquals("The files are on the card", songs.size, folder.list()!!.size)
    }

    // Fixes: Songs fetched from TIDAL and thrown away while the download folder is missing
    @Test fun theDownloadsGoOnAtOnceInAnotherFolderThatTheListenerPicks() {
        app.settings.update { it.copy(downloadFolder = "") }
        assertEverySongArrives()
        assertEquals("Nothing went to the card", 0, folder.list()!!.size)
    }
}
