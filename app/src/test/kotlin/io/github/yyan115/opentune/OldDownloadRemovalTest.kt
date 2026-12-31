package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A download of an early version that could not move into a file of its own, as with a full
 * storage, is removed like any other download.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OldDownloadRemovalTest {
    // Fixes: Old download that could not be removed from the device
    // Fixes the kind (table): Old download that could not be removed from the device
    @Test fun anOldDownloadLeavesTheDeviceWithAllItKept() {
        val application = ApplicationProvider.getApplicationContext<OpenTuneApp>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(application).declareActionUnbindable(it) }
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            // Twice in a row, so that nothing of the first removal stands in the way of the next.
            repeat(2) {
                stage.makeOld()
                // The next start of the app removes what the interrupted download left.
                stage.app.downloads.cleanUp()
                assertTrue(stage.old)
                val model = MainViewModel(stage.app)
                model.removeLocal(checkNotNull(stage.app.library.get(stage.song.id)))
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (stage.saved && System.nanoTime() < end) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(1)
                }
                assertEquals(model.state.value.message.orEmpty(), false, stage.saved)
                assertEquals(emptyList<String>(), stage.wrongFiles())
                assertEquals(false, stage.app.sources.offlineFile(stage.song.id).exists())
                assertEquals(emptySet<String>(), stage.app.sources.cache.keys)
            }
        }
    }
}
