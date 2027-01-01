package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * The player service of the app and the model of its screen in a test without a phone, as the app
 * runs them. The songs are files on the device, and their sound goes to an output that plays on the
 * clock of the test.
 */
@UnstableApi
class ServiceStage : ExternalResource() {
    val app: OpenTuneApp get() = ApplicationProvider.getApplicationContext()
    private lateinit var service: ServiceController<PlaybackService>
    private val models = ViewModelStore()
    private val controllers = mutableListOf<MediaController>()
    private var ended = false
    lateinit var model: MainViewModel
        private set

    /** The player as the service holds it, which everything that controls the app reaches. */
    val player: Player get() = checkNotNull(PlaybackService.openSession).player

    /** The ids of the songs of the queue, in their order. */
    val queue get() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }

    override fun before() {
        app.audioOutputs = { TimedOutput(it) }
        start()
    }

    private fun start(waits: Boolean = true) {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        )
        model = MainViewModel(app)
        models.put("model", model)
        ended = false
        if (waits) until("the screen knows the player") { model.state.value.playback.known }
    }

    /**
     * Ends the screen and the service and starts both again, as a new start of the app does. It
     * waits for the queue of the screen unless [waits] is off.
     */
    fun restart(waits: Boolean = true) {
        end()
        start(waits)
    }

    /** Ends the screen and the service, as Android does when the app is no longer needed. */
    fun end() {
        ended = true
        controllers.forEach(MediaController::release)
        controllers.clear()
        models.clear()
        service.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    override fun after() {
        if (!ended) {
            // The process keeps what a test leaves behind, so no test leaves its songs in the
            // queue.
            model.stopPlayback()
            until("the queue is empty") { player.mediaItemCount == 0 }
            end()
        }
        app.audioOutputs = { it }
    }

    /**
     * Lets the time of the player and of the screen go on until [done] holds. A wait fails only
     * when the time of the test has gone on by five minutes and 30 seconds have passed on the
     * machine as well. The time of the test moves a step at a time, so the first bound is the same
     * number of steps on a slow machine as on a fast one. The second one gives the threads beside
     * the main thread their time on a fast machine.
     */
    fun until(what: String, done: () -> Boolean) {
        val endOfTest = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(5)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!done()) {
            val inTime = SystemClock.elapsedRealtime() < endOfTest || System.nanoTime() < end
            assertTrue("Waited for: $what", inTime)
            step()
        }
    }

    /**
     * Lets the time of the player and of the screen go on for [ms]. Each step waits until the
     * playback thread has done what became due, and sleeps only while another thread of the player
     * has work. The work that the app started on its other threads has ended at the return, so a
     * test can say that a thing did not happen.
     */
    fun pass(ms: Long) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) stepWithThePlayer()
        // A test that holds a request back on purpose keeps a thread busy, so the wait is short.
        val _ = AppThreads.awaitFree(SETTLE_MS)
        step()
    }

    private fun step() {
        shadowOf(Looper.getMainLooper()).idleFor(STEP)
        Thread.sleep(1)
    }

    private fun stepWithThePlayer() {
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(STEP)
        val engine = engine()
        if (engine != null && engine.playbackLooper.thread.isAlive) {
            // Returns when the playback thread has done all that is due.
            shadowOf(engine.playbackLooper).idle()
            main.idle()
            if (atRest(engine)) return
        }
        // A thread beside the player has to finish first, such as the one that loads a song.
        Thread.sleep(1)
    }

    private fun atRest(player: Player) = !player.isLoading &&
        (
            player.isPlaying || player.playbackState == Player.STATE_IDLE ||
                player.playbackState == Player.STATE_ENDED
            )

    /** The player below the one that the session shows, or null when no service runs. */
    private fun engine(): ExoPlayer? {
        var player: Player? = PlaybackService.openSession?.player
        while (player is ForwardingPlayer) player = player.wrappedPlayer
        return player as? ExoPlayer
    }

    /** Songs on the device that play for [seconds], with the ids "local:song-0" and on. */
    fun songs(count: Int, seconds: Int = 60): List<Track> {
        // Each length has a file of its own, or a second call would change the songs of the first.
        // A file is written once, because the player may be reading it at the next call.
        val folder = File(app.filesDir, "stage-songs-$seconds").apply { val _ = mkdirs() }
        val file = File(folder, "song-0.wav").takeIf(File::isFile)
            ?: Songs(folder, count = 1, seconds = seconds).file("song-0")
        return List(count) {
            Track(
                "local:song-$it",
                "Song $it",
                "Artist",
                "Album",
                durationMs = seconds * 1_000L,
                localUri = Uri.fromFile(file).toString()
            )
        }
    }

    /** Gives the service a start, as Android does for a button of the widget or of a headset. */
    fun start(button: Intent) {
        val _ = service.get().onStartCommand(button, 0, 1)
    }

    /** Plays [tracks] as a tap on the first one does, and waits until it is heard. */
    fun play(tracks: List<Track>) {
        model.play(tracks)
        until("the first song plays") { queue == tracks.map(Track::id) && player.isPlaying }
    }

    /** The browser of a car, which reads the lists of the app and plays from them. */
    fun browser(): MediaBrowser {
        val future = MediaBrowser.Builder(
            app,
            SessionToken(app, ComponentName(app, PlaybackService::class.java))
        ).buildAsync()
        until("the browser is connected") { future.isDone }
        return future.get().also(controllers::add)
    }

    /** A controller as a car, a watch or another app has it, through the session of the service. */
    fun controller(): MediaController {
        val future = MediaController.Builder(
            app,
            SessionToken(app, ComponentName(app, PlaybackService::class.java))
        ).buildAsync()
        until("the controller is connected") { future.isDone }
        return future.get().also(controllers::add)
    }

    private companion object {
        val STEP: Duration = Duration.ofMillis(20)
        const val SETTLE_MS = 100L
    }
}
