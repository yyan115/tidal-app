package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A removed music folder leaves no song of it behind, in the library or in the queue. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FolderRemovalLeftoversTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val emptyPlayer = EmptyPlayer()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private lateinit var scenario: ActivityScenario<MainActivity>

    private val model: MainViewModel
        get() {
            var found: MainViewModel? = null
            scenario.onActivity { found = ViewModelProvider(it)[MainViewModel::class.java] }
            return checkNotNull(found)
        }

    @Before fun open() {
        app.settings.update { it.copy(welcomeDone = true) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitThePlayer(model)
    }

    @After fun close() {
        instrumentation.runOnMainSync { model.stopPlayback() }
        scenario.close()
        for (kept in app.contentResolver.persistedUriPermissions) {
            app.contentResolver.releasePersistableUriPermission(
                kept.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 60_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited for $what" }
            Thread.sleep(20)
        }
    }

    private fun songsOf(tree: Uri): List<Track> =
        app.library.localTracks().filter { it.localUri.orEmpty().startsWith("$tree/") }

    private fun remove(tree: Uri) {
        val folder = app.library.folders().single { it.uri == tree.toString() }
        runBlocking { model.removeDeviceFolder(folder.id).join() }
    }

    // Fixes: Songs left in the library after a folder was removed during its first scan
    @Test fun removingAFolderDuringItsFirstScanLeavesNoSong() {
        val tree = OutsidePicker(scenario).folder("big-${System.nanoTime()}", songs = 400)
        runBlocking { model.addDeviceFolder(tree).join() }
        waitFor("the first songs") { songsOf(tree).size >= 5 }
        assertTrue("The scan is over too soon", app.folders.scans.value.values.any { it.running })
        remove(tree)
        // The file that was read at the moment of the removal is read to its end.
        app.waitForTheFolders()
        assertTrue("The scan still shows", app.folders.scans.value.isEmpty())
        assertEquals(emptyList<String>(), songsOf(tree).map { it.title })
    }

    // Fixes: Music stopping at songs of a removed folder that stayed in the queue
    @Test fun theSongsOfARemovedFolderLeaveTheQueue() {
        val tree = OutsidePicker(scenario).folder("queued-${System.nanoTime()}", songs = 3)
        runBlocking { model.addDeviceFolder(tree).join() }
        waitFor("the scan") { songsOf(tree).size == 3 && app.folders.scans.value.isEmpty() }
        val songs = songsOf(tree)
        instrumentation.runOnMainSync { model.play(songs, 0) }
        waitFor("the queue") { model.state.value.playback.queue.size == 3 }
        remove(tree)
        waitFor("an empty queue") { model.state.value.playback.queue.isEmpty() }
    }
}
