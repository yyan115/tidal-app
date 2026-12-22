package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The screen shows the queue of the last session when the app starts, as the player gives it. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class QueueRestoreAtStartTest {
    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule val compose = createEmptyComposeRule()

    @Test fun theScreenShowsTheSavedQueueWithItsPlaceAndSource() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as OpenTuneApp
        val file = File(app.filesDir, "restore-start.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open("night-walk.flac")
            .use { it.copyTo(file.outputStream()) }
        val songs = (1..3).map {
            Track(
                "local:restore-start-$it",
                "Restore Start $it",
                "Start test",
                localUri = Uri.fromFile(file).toString()
            ).also(app.library::save)
        }
        // An earlier version of the app wrote the source with the songs.
        val saved = SavedQueueFiles(context)
        saved.place.edit().clear().commit()
        saved.songs.edit().clear()
            .putString("queue", JsonCodec.encodeTracks(songs)).putInt("index", 2)
            .putString("source", "Saved list").commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: MainViewModel
            scenario.onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
            // The queue arrives from the player, and its source with the answer to the request a
            // moment later, so the wait is for both.
            compose.waitUntil(20_000) {
                model.state.value.playback.let { it.queue.size == 3 && it.source == "Saved list" }
            }
            val shown = model.state.value.playback
            assertEquals(songs.map(Track::id), shown.queue.map(Track::id))
            assertEquals(2, shown.index)
            assertEquals("Saved list", shown.source)
            compose.runOnIdle { model.stopPlayback() }
        }
    }
}
