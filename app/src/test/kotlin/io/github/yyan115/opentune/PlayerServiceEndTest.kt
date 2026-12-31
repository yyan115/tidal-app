package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.unresolvedItem
import java.lang.ref.WeakReference
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowPendingIntent

/**
 * The player service after it has ended. The app and the process live on, so whatever still knows
 * the service keeps it in memory with its player and its session.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayerServiceEndTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Starts the service, lets [use] use it and ends it. Nothing of the test keeps it. */
    private fun endedService(use: () -> Unit): WeakReference<PlaybackService> {
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        idle()
        use()
        idle()
        val ended = WeakReference(service.get())
        service.destroy()
        idle()
        return ended
    }

    private fun assertLetGo(what: String, ended: WeakReference<PlaybackService>) {
        // The stand-in of Robolectric keeps every PendingIntent with the context that made it.
        // Android keeps only a token in the system, so the list is dropped here.
        ShadowPendingIntent.reset()
        // It also keeps every callback of the network that was ever registered.
        ShadowConnectivityManager.reset()
        for (round in 1..100) {
            if (ended.get() == null) break
            System.gc()
            idle()
            Thread.sleep(10)
        }
        assertNull("$what: the ended service is still held", ended.get())
    }

    private fun player() = checkNotNull(PlaybackService.openSession).player

    // Fixes: Memory of the player kept after playback had ended
    @Test fun anEndedPlayerIsLetGo() {
        assertLetGo("a service that started", endedService {})
    }

    // Fixes the kind (table): Memory of the player kept after playback had ended
    @Test fun anEndedPlayerIsLetGoWhateverItDid() {
        val uses = listOf<Pair<String, () -> Unit>>(
            "nothing" to {},
            "a queue that was set and emptied" to {
                val songs =
                    List(3) { io.github.yyan115.opentune.core.Track("local:$it", "$it", "") }
                player().setMediaItems(songs.map { unresolvedItem(it) })
                idle()
                player().clearMediaItems()
            },
            "a queue that is still held" to {
                val song = io.github.yyan115.opentune.core.Track("local:held", "Held", "")
                player().setMediaItems(listOf(unresolvedItem(song)))
            }
        )
        for ((what, use) in uses) assertLetGo(what, endedService(use))
    }
}
