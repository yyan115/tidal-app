package io.github.yyan115.opentune

import android.content.ComponentName
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A car, a headset or a watch picks a song of a list. The player reads the list before it plays,
 * and a failure of that read that is not a network error must not end the app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class CarPickFaultTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private lateinit var player: MediaController

    @Before fun connect() {
        player = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
    }

    @After fun disconnect() {
        app.replaceTidal(null)
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
            player.release()
        }
    }

    // Fixes: Crash when a car or headset picks a song and its list cannot be read
    @Test fun aListThatCannotBeReadDoesNotEndTheApp() {
        val since = System.currentTimeMillis()
        // The account is read once, when the player asks whether it may load the list from TIDAL.
        val broken = AtomicBoolean()
        val store = object : SessionStore {
            override fun read(): Session? {
                check(!broken.compareAndSet(true, false)) { "The session cannot be read" }
                return null
            }

            override fun write(session: Session) = Unit

            override fun clear() = Unit
        }
        app.replaceTidal(TidalClient({ ClientIdentity("test-client", "test-secret") }, store))
        broken.set(true)
        instrumentation.runOnMainSync {
            player.setMediaItem(MediaItem.Builder().setMediaId("in:album:7|9").build())
        }
        val line = detailOf(Fault.CAR_BROWSE_FAILED, app.faultLine(Fault.CAR_BROWSE_FAILED, since))
        assertTrue(line, line.startsWith("song picked by the app: "))
        assertTrue(line, line.contains("The session cannot be read"))
        app.replaceTidal(null)

        // The player goes on: a song that is picked next is queued.
        val file = File(app.filesDir, "car-pick-fault.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        val song = Track(
            "local:car-pick-fault",
            "Car Pick Fault",
            "Car test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000
        ).also(app.library::save)
        instrumentation.runOnMainSync { player.setMediaItem(app.sources.unresolved(song)) }
        val end = System.currentTimeMillis() + 20_000
        var queued = ""
        // The player of the service is asked. A controller shows a song before the service has it.
        while (queued != song.id && System.currentTimeMillis() < end) {
            instrumentation.runOnMainSync {
                queued = PlaybackService.openSession?.player?.currentMediaItem?.mediaId.orEmpty()
            }
            Thread.sleep(100)
        }
        assertEquals(song.id, queued)
    }
}
