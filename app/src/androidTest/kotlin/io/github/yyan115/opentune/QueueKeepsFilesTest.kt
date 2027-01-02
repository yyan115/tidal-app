package io.github.yyan115.opentune

import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A queue that plays a song after its download was removed or made again. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class QueueKeepsFilesTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val emptyPlayer = EmptyPlayer()

    // A download that was removed is a stream again. This holds the answer for it, so that no
    // fault of the stream arrives while the test goes to another song.
    @get:Rule(order = -1)
    val tidal = FakeTidal()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val directory get() = File(app.filesDir, "queue-files")
    private lateinit var scenario: ActivityScenario<MainActivity>

    private val model: MainViewModel
        get() {
            var found: MainViewModel? = null
            scenario.onActivity { found = ViewModelProvider(it)[MainViewModel::class.java] }
            return checkNotNull(found)
        }

    @Before fun open() {
        directory.mkdirs()
        app.settings.update { it.copy(welcomeDone = true, offline = false) }
        tidal.hold = "playbackinfo"
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitThePlayer(model)
    }

    @After fun close() {
        instrumentation.runOnMainSync { model.stopPlayback() }
        tidal.hold = null
        scenario.close()
        directory.deleteRecursively()
    }

    private fun audio(name: String): Uri {
        val file = File(directory, "$name.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return Uri.fromFile(file)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited for $what" }
            Thread.sleep(50)
        }
    }

    /** Plays the song at [place] of the queue and waits until the library has it as played. */
    private fun reach(place: Int, id: String) {
        instrumentation.runOnMainSync { model.jumpTo(place) }
        waitFor("song $place") {
            model.state.value.playback.track?.id == id &&
                app.library.recent().firstOrNull()?.id == id
        }
    }

    // Fixes: Removed download back, or a newer one lost, after a song of the queue played
    @Test fun aRemovedDownloadStaysRemovedAndANewOneStaysWhenTheQueueReachesThem() {
        val first = runBlocking { app.importer.import(audio("first"), direct = true) }
        val queued = Track("2801801", "Queued", "Artist", localUri = "${audio("queued")}")
        app.library.save(queued)
        instrumentation.runOnMainSync { model.play(listOf(first, queued), 0) }
        waitFor("the first song") { model.state.value.playback.track?.id == first.id }
        runBlocking { model.removeLocal(queued).join() }
        assertEquals(null, app.library.get(queued.id)?.localUri)
        reach(1, queued.id)
        assertEquals("The removed download came back", null, app.library.get(queued.id)?.localUri)
        val newer = "${audio("queued again")}"
        app.library.save(queued.copy(localUri = newer))
        reach(0, first.id)
        reach(1, queued.id)
        assertEquals("The new download was lost", newer, app.library.get(queued.id)?.localUri)
    }
}
