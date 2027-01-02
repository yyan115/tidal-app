package io.github.yyan115.opentune

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.preview.TestDocumentsProvider
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The downloads in a folder of a memory card outlive a time without the card. The provider of the
 * tests stands for the card, and a file named .offline takes it out. A download whose file the
 * listener deleted is a stream again, as before.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadsOnACardTest {
    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule(order = -1)
    val outputs = AndroidOutputs()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val storage get() = File(app.filesDir, "documents-test")
    private val folder get() = File(storage, "card-test")
    private val card get() = File(storage, ".offline")
    private val tree: Uri
        get() = DocumentsContract.buildTreeDocumentUri(
            "${app.packageName}.testdocuments",
            "root/card-test"
        )
    private val songs = (1..3).map {
        Track(
            "281000$it",
            "Card $it",
            "Card Artist",
            durationMs = 30_000,
            addedAt = 1_700_000_000_000L + it
        )
    }

    // The oldest download is looked at last, and its file is gone for sure. When it has left the
    // library, the start of the app has looked at every download.
    private val last = Track(
        "2810000",
        "Last",
        "Card Artist",
        localUri = "file:///sdcard/Music/OpenTune/gone-for-good.flac",
        addedAt = 1L
    )

    @Before fun downloadIntoTheFolder() {
        folder.mkdirs()
        app.settings.update {
            it.copy(downloadFolder = tree.toString(), welcomeDone = true, offline = false)
        }
        val audio = instrumentation.context.assets.open("night-walk.flac").use { it.readBytes() }
        for (song in songs) {
            val file = runBlocking {
                app.downloadFiles.create(song.id, "${song.title}.flac", "audio/flac") {
                    it.write(audio)
                }
            }
            app.downloads.saveFinished(song.copy(localUri = file.uri.toString()), file)
        }
    }

    @After fun putTheCardBack() {
        card.delete()
        folder.deleteRecursively()
    }

    private fun takeTheCardOut() = card.writeText("")

    private fun await(what: String, seconds: Int = 20, met: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!met()) {
            assertTrue("After $seconds s: $what", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    /** Opens the app, waits until it has looked at every download, and lets [then] use it. */
    private fun start(then: (MainViewModel) -> Unit = {}) {
        // Saved with its old date, so that it is the last one that the app looks at.
        app.library.save(last)
        assertEquals(last.id, app.library.localTracks().last().id)
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            await("the app has looked at its downloads") {
                app.library.get(last.id)?.onDevice == false
            }
            var model: MainViewModel? = null
            screen.onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
            val found = model!!
            awaitThePlayer(found)
            then(found)
        }
    }

    private fun downloaded() = songs.filter { app.library.get(it.id)?.onDevice == true }

    /** The songs that the screens show as being on the device. */
    private fun shown(model: MainViewModel) =
        songs.filter { song -> model.state.value.local.any { it.id == song.id } }

    private fun play(model: MainViewModel, song: Track) =
        instrumentation.runOnMainSync { model.play(listOf(song)) }

    // Fixes: Downloads on a memory card lost from the library when the card was away
    @Test fun aStartWithoutTheCardKeepsTheDownloadsAndTheyPlayOfflineWhenItIsBack() {
        takeTheCardOut()
        start { model -> await("the screens show the downloads") { shown(model) == songs } }
        assertEquals("After a start without the card", songs, downloaded())
        card.delete()
        app.settings.update { it.copy(offline = true) }
        start { model ->
            play(model, songs[1])
            await("the file on the card is heard") { outputs.playedMs() > 300 }
        }
        assertEquals("After a start with the card", songs, downloaded())
        assertEquals("Nothing was streamed", 0, streams())
    }

    private fun streams() = tidal.log.count { it.contains("playbackinfopostpaywall") }

    // Fixes: Downloads on a memory card lost from the library when the card was away
    @Test fun aSongThatIsPlayedWithoutTheCardIsStreamedAndStaysADownload() {
        val segments = FlacSegments()
        tidal.manifest = segments.manifest(tidal.audioAddress)
        start { model ->
            takeTheCardOut()
            play(model, songs[0])
            await("the song is streamed") { streams() > 0 }
        }
        assertEquals(songs, downloaded())
    }

    @Test fun aFileThatTheListenerDeletedMakesItsSongAStreamAgainAndNoOther() {
        assertTrue(File(folder, "Card 2.flac").delete())
        start()
        assertEquals(listOf(songs[0], songs[2]), downloaded())
    }

    private fun shell(command: String) =
        instrumentation.uiAutomation.executeShellCommand(command).use {
            val _ = ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }

    // Android takes the access to a folder away when the listener deletes it in the app for files.
    // The test never had the access to this one, and only the shell makes and deletes it.
    @Test fun aDeletedFolderOfThePhoneLosesItsDownloadsAndOneWithoutAccessKeepsThem() {
        val tree = DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Music/deleted-test"
        )
        val file = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            "primary:Music/deleted-test/song.flac"
        )
        val song = songs[0].copy(id = "2810009", localUri = "$file")
        app.library.saveDownload(song, "deleted-key")
        try {
            shell("mkdir -p /sdcard/Music/deleted-test")
            start()
            assertTrue("The folder is there", app.library.get(song.id)?.onDevice == true)
            shell("rm -r /sdcard/Music/deleted-test")
            start()
            assertFalse("The folder was deleted", app.library.get(song.id)?.onDevice == true)
            assertEquals("The downloads of the other folder", songs, downloaded())
        } finally {
            shell("rm -rf /sdcard/Music/deleted-test")
        }
    }

    @Test fun theStartOpensNoFileOfAFolderWithTenThousandDownloads() {
        val many = (0 until 10_000).map { number ->
            val name = "Many $number.flac"
            File(folder, name).createNewFile()
            val file = DocumentsContract.buildDocumentUriUsingTree(tree, "root/card-test/$name")
            Track("29${100_000 + number}", "Many $number", "Card Artist", localUri = "$file")
        }
        val opened = TestDocumentsProvider.opened.get()
        var gone = emptyList<Track>()
        val list = measureTimeMillis { gone = app.downloadFiles.gone.among(many) }
        assertEquals(emptyList<Track>(), gone)
        assertEquals("Files that were opened", 0, TestDocumentsProvider.opened.get() - opened)
        val each = measureTimeMillis {
            assertFalse(many.any { !app.downloadFiles.readable(Uri.parse(it.localUri)) })
        }
        val _ = Log.i(
            "DownloadsOnACardTest",
            "10000 downloads: $list ms as a list, $each ms opened"
        )
    }
}
