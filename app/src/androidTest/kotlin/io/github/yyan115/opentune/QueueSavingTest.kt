package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.QueueSaver
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The playback service saves the queue and the place in it, so that they are kept when the app is
 * swiped away.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class QueueSavingTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val saved get() = app.getSharedPreferences(
        "playback",
        android.content.Context.MODE_PRIVATE
    )

    private fun tracks(count: Int, uri: String) = (1..count).map {
        Track(
            "local:save-$it",
            "Saved $it",
            "Save test",
            "Local audio checks",
            durationMs = 30_000,
            localUri = uri,
            quality = "FLAC"
        )
    }

    private fun uri(): String {
        val file = File(app.filesDir, "save-test.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        return Uri.fromFile(file).toString()
    }

    @Before fun prepare() {
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
    }

    /** The index or the position of the saved queue, as the next start reads it. */
    private fun place(name: String) = SavedQueueFiles(app).values()[name]

    private fun savedTitles() =
        JsonCodec.decodeTracks(saved.getString("queue", "[]").orEmpty()).map(Track::title)

    @Test fun theQueueTheIndexAndTheMarksAreSavedByTheService() {
        val list = tracks(4, uri())
        compose.runOnIdle { model.play(list) }
        compose.waitUntil(15_000) {
            model.state.value.playback.queue.size == 4 && model.state.value.playback.playing
        }
        compose.runOnIdle {
            model.queue(list[0].copy(id = "local:save-extra", title = "Saved Extra"))
        }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.queue.size == 5 }
        compose.runOnIdle { model.next() }
        compose.waitUntil(15_000) { model.state.value.playback.index == 1 }
        // The service writes a moment after the last change.
        compose.waitUntil(10_000) { place("index") == 1 && savedTitles().size == 5 }
        assertEquals(
            listOf("Saved 1", "Saved Extra", "Saved 2", "Saved 3", "Saved 4"),
            savedTitles()
        )
        assertEquals(
            listOf(false, true, false, false, false),
            QueueOrder.decode(saved.getString("manual", null), 5)
        )
    }

    /** Whether no thread is in the code that writes the queue. */
    private fun nobodySaves() = Thread.getAllStackTraces().values.none { stack ->
        stack.any { it.className.startsWith(QueueSaver::class.java.name) }
    }

    /**
     * The service may stop a moment after the queue was emptied, so it saves the empty queue at
     * once and not after the pause that follows other changes. The player tells the service of the
     * change in its next task on the main thread, and the test reads the saved queue in the task
     * after that one. So no time of the machine is in this test.
     */
    @Test fun aQueueThatWasEmptiedIsNotSavedAnyMore() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        compose.runOnIdle { model.play(tracks(2, uri())) }
        // A queue that is emptied while the write of the songs still holds its lock is written
        // behind it, so the test waits for that write to end.
        compose.waitUntil(15_000) { savedTitles().size == 2 && nobodySaves() }
        instrumentation.runOnMainSync {
            checkNotNull(PlaybackService.openSession).player.clearMediaItems()
        }
        var left = listOf("not read")
        instrumentation.runOnMainSync { left = savedTitles() }
        assertEquals("The saved queue right after the queue was emptied", emptyList<String>(), left)
    }

    @Test fun aQueueOfThousandsOfTracksIsSavedWhole() {
        val list = tracks(3_000, uri())
        compose.runOnIdle { model.play(list) }
        compose.waitUntil(30_000) { model.state.value.playback.queue.size == 3_000 }
        compose.waitUntil(15_000) { savedTitles().size == 3_000 }
        assertEquals("Saved 3000", savedTitles().last())
    }

    @Test fun thePositionIsSavedWhilePlaying() {
        compose.runOnIdle { model.play(tracks(2, uri())) }
        compose.waitUntil(15_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.seek(12_000) }
        compose.waitUntil(20_000) { (place("position") as? Long ?: 0) >= 12_000 }
        assertTrue(place("position") as Long >= 12_000)
    }
}
