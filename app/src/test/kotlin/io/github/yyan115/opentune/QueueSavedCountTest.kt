package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PlaylistHome
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/** The message of a queue that was saved as a playlist counts the songs of the playlist. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueSavedCountTest {
    private val stage = PageStage(total = 2).also { it.connect() }

    private fun saved(home: PlaylistHome): String? {
        val model = MainViewModel(stage.app)
        val (first, second) = stage.songs()
        val ui = ReflectionHelpers.getField<MutableStateFlow<AppState>>(model, "ui")
        ui.update {
            it.copy(playback = it.playback.copy(queue = listOf(first, second, first, first)))
        }
        // The test has no player service, and the app says so once. That message comes first.
        await(model) { it != null }
        model.messageShown()
        model.saveQueueAsPlaylist("Night drives", home)
        await(model) { it?.contains("Night drives") == true }
        return model.state.value.message
    }

    private fun await(model: MainViewModel, done: (message: String?) -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!done(model.state.value.message)) {
            check(System.nanoTime() < end) { "No message, ${model.state.value.message}" }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    // Fixes: Saved queue with a song twice reported with more tracks than its playlist holds
    // Fixes the kind (table): Saved queue with a song twice reported with more tracks than its playlist holds
    @Test fun aQueueWithASongSeveralTimesCountsItOnce() {
        val homes = listOf(PlaylistHome.Device, PlaylistHome.Account)
        val expected = homes.map { it to "Saved 2 tracks as Night drives" }
        assertEquals(expected, homes.map { it to saved(it) })
    }
}
