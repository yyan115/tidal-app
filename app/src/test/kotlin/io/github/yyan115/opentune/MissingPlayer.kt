package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf

/**
 * Waits until [model] has said that its player does not start. A model without its player says so
 * at a moment of its own, and a test that looks for another message begins after it.
 */
@UnstableApi
internal fun awaitTheMissingPlayer(model: MainViewModel) {
    val said = model.getApplication<OpenTuneApp>().getString(R.string.notify_service_failed)
    val end = System.nanoTime() + 30_000_000_000L
    while (model.state.value.message != said) {
        assertTrue("No message about the player", System.nanoTime() < end)
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(1)
    }
    model.messageShown()
}
