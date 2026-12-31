package io.github.yyan115.opentune

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.unresolvedItem
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowPendingIntent
import org.robolectric.util.ReflectionHelpers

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

    /**
     * The songs of a queue are on their way to the device when the queue is emptied, and the
     * service ends before the background gets to the write of the empty queue.
     */
    @Test fun anEmptiedQueueThatWaitsForTheDeviceIsWrittenAfterTheServiceHasEnded() {
        val service = Robolectric.buildService(PlaybackService::class.java)
        val storage = SlowStorage(service.get().baseContext, seconds = 20)
        ReflectionHelpers.setField(ContextWrapper::class.java, service.get(), "mBase", storage)
        val _ = service.create()
        idle()
        val saved = app.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val songs = List(3) { Track("local:$it", "$it", "") }
        storage.slow = true
        player().setMediaItems(songs.map { unresolvedItem(it) })
        // The service writes a queue a second after it changed.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertTrue("The songs are not written", storage.writing.await(10, TimeUnit.SECONDS))
        val busy = CountDownLatch(1)
        repeat(Runtime.getRuntime().availableProcessors() + 1) {
            val _ = app.background.launch(Dispatchers.Default) { busy.await() }
        }
        player().clearMediaItems()
        idle()
        service.destroy()
        busy.countDown()
        storage.written.countDown()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (saved.getString("queue", null) != "[]" && System.nanoTime() < end) Thread.sleep(1)
        assertEquals("The emptied queue was lost", "[]", saved.getString("queue", null))
    }

    // Fixes: Memory of the player kept after playback had ended
    @Test fun anEndedPlayerIsLetGo() {
        assertLetGo("a service that started", endedService {})
    }

    // Fixes the kind (table): Memory of the player kept after playback had ended
    @Test fun anEndedPlayerIsLetGoWhateverItDid() {
        val uses = listOf<Pair<String, () -> Unit>>(
            "nothing" to {},
            "a queue that was set and emptied" to {
                val songs = List(3) { Track("local:$it", "$it", "") }
                player().setMediaItems(songs.map { unresolvedItem(it) })
                idle()
                player().clearMediaItems()
            },
            "a queue that is still held" to {
                val song = Track("local:held", "Held", "")
                player().setMediaItems(listOf(unresolvedItem(song)))
            }
        )
        for ((what, use) in uses) assertLetGo(what, endedService(use))
    }
}
