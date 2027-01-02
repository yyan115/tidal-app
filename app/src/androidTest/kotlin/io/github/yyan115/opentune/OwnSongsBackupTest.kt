package io.github.yyan115.opentune

import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * A playlist of the listener's own files on its way to another phone: a backup, a library without
 * the song and without its file, the restore, and then the file under another name. The files are
 * real ones, served by the document provider of the debug build.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OwnSongsBackupTest {
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(screen)

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val folder get() = File(app.filesDir, "documents-test/own-backup")
    private val title = "Own songs"

    @Before fun prepare() {
        folder.deleteRecursively()
        folder.mkdirs()
        screen.runOnIdle {
            model.settings { it.copy(welcomeDone = true, setupPending = false, offline = true) }
        }
        screen.awaitThePlayer(model)
    }

    @After fun removeTheFiles() {
        folder.deleteRecursively()
    }

    private fun copy(name: String) {
        InstrumentationRegistry.getInstrumentation().context.assets.open("night-walk.flac")
            .use { input -> File(folder, name).outputStream().use(input::copyTo) }
    }

    private fun document(name: String): Uri = DocumentsContract.buildDocumentUriUsingTree(
        DocumentsContract.buildTreeDocumentUri("${app.packageName}.testdocuments", "root"),
        "root/own-backup/$name"
    )

    private fun add(name: String): Track {
        copy(name)
        return runBlocking { app.importer.import(document(name), direct = true) }
    }

    private fun playlist() = app.library.playlists().single { it.title == title }

    private fun songs() = app.library.playlistTracks(playlist().id)

    private fun missingRows() = screen.onAllNodesWithTag("file-missing").fetchSemanticsNodes().size

    @Test fun aRestoredSongWaitsForItsFileAndPlaysOnceItIsAdded() {
        val song = add("walk.flac")
        assertEquals("walk.flac", song.fileName)
        assertEquals(File(folder, "walk.flac").length(), song.fileSize)
        app.library.addToPlaylist(app.library.createPlaylist(title).id, song)
        app.library.recordPlay(song, 60_000, 1_700_000_000_000)
        val backup = BackupManager(app).text()

        // The new phone has neither the song nor its file.
        app.library.deletePlaylist(playlist().id)
        app.library.removeLocal(song.id)
        app.library.writableDatabase.delete("plays", "track_id=?", arrayOf(song.id))
        folder.listFiles()?.forEach { it.delete() }
        assertEquals(1, BackupManager(app).restore(backup).plays)
        val missing = songs().single()
        assertTrue(missing.isMissingFile)

        val page = playlist().let {
            Release(it.id, it.title, "", type = ReleaseType.PLAYLIST)
        }
        screen.runOnIdle { model.open(page) }
        screen.scrollUntilThere("detail-list", hasTestTag("file-missing"), timeoutMillis = 20_000)
        assertEquals(1, missingRows())
        screen.onNodeWithTag("file-missing").performScrollTo().performClick()
        val why = app.getString(R.string.error_file_unreadable)
        screen.waitUntil(20_000) {
            screen.onAllNodesWithText(why).fetchSemanticsNodes().isNotEmpty()
        }

        // The file comes to the new phone under another name.
        val added = add("renamed.flac")
        assertEquals(missing.id, added.id)
        screen.waitUntil(20_000) { missingRows() == 0 }
        val connected = songs().single()
        assertTrue(connected.onDevice)
        assertEquals(listOf(connected.id), app.library.exportPlays().map { it.track.id })
        screen.runOnIdle { model.play(listOf(connected)) }
        screen.waitUntil(20_000) { model.state.value.playback.playing }
        screen.runOnIdle { model.clearQueue() }
    }
}
