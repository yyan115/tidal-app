package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Playback that starts and ends with no screen of the app, as from a headset, a car, a watch or the
 * widget. The player brings back the queue of the last session when it is asked to play with an
 * empty queue, and it goes on with similar music when its queue ends. No activity of the app runs.
 *
 * Android 15 can refuse the audio focus to an app with no screen and no foreground service, and a
 * song that starts then pauses at once. So the tests that bring the queue back check the queue and
 * the state of the player, and a song that must play is started by the stand-in of a car, which
 * presses play through the transport controls of Android, as a watch does.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackWithoutScreenTest {
    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private val car = CompanionApp()
    private lateinit var player: MediaController
    private lateinit var settingsBefore: Settings
    private var started = 0L

    @Before fun connect() {
        started = System.currentTimeMillis()
        settingsBefore = app.settings.state.value
        app.settings.update { it.copy(offline = false, autoplay = true) }
        player = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
        resetModes()
    }

    // The player of the service outlives a test, and shuffle, repeat and the wish to play of one
    // test would otherwise carry into the next one.
    private fun resetModes() = instrumentation.runOnMainSync {
        player.playWhenReady = false
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.shuffleModeEnabled = false
    }

    @After fun disconnect() {
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
        }
        resetModes()
        instrumentation.runOnMainSync { player.release() }
        app.settings.update { settingsBefore }
        car.disallow()
    }

    private fun await(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 25_000
        while (!met()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(200)
        }
    }

    private fun <T> onMain(read: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = read() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun ids() = onMain {
        (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
    }

    private fun song(id: String, title: String, asset: String): Track {
        val file = File(app.filesDir, "without-screen-$id.flac")
        instrumentation.context.assets.open(asset).use { input ->
            file.outputStream().use(input::copyTo)
        }
        return Track(id, title, "Resume test", localUri = Uri.fromFile(file).toString()).also(
            app.library::save
        )
    }

    private fun songs() = (1..3).map {
        song("local:without-screen-$it", "Song $it", "night-walk.flac")
    }

    /**
     * Writes the queue the way the service wrote it at the end of the last session. The third song
     * was added by hand, the second one plays, and the queue is shuffled and repeats.
     */
    private fun saveLastSession(list: List<Track>) {
        context.getSharedPreferences("playback", android.content.Context.MODE_PRIVATE).edit()
            .putString(
                "queue",
                list.joinToString(",", "[", "]") { JsonCodec.encodeTrack(it).toString() }
            ).putString("manual", QueueOrder.encode(listOf(false, false, true)))
            .putInt("index", 1).putLong("position", 4_000).putBoolean("shuffle", true)
            .putInt("repeat", Player.REPEAT_MODE_ALL).commit()
    }

    private fun assertLastSessionResumed(list: List<Track>) {
        await("the saved queue is back") { ids() == list.map(Track::id) }
        await("the player prepared the queue") {
            onMain { player.playbackState != Player.STATE_IDLE }
        }
        onMain {
            assertEquals("The saved song plays", 1, player.currentMediaItemIndex)
            assertTrue("It goes on from the saved place", player.currentPosition >= 4_000)
            assertTrue("Shuffle is as it was saved", player.shuffleModeEnabled)
            assertEquals("Repeat is as it was saved", Player.REPEAT_MODE_ALL, player.repeatMode)
            val marks = (0 until player.mediaItemCount).map {
                player.getMediaItemAt(it).mediaMetadata.extras?.getBoolean("manual") == true
            }
            assertEquals("The song added by hand is marked", listOf(false, false, true), marks)
        }
    }

    @Test fun aPlayRequestOnAnEmptyPlayerPlaysTheSavedQueue() {
        val list = songs().also(::saveLastSession)
        instrumentation.runOnMainSync { player.play() }
        assertLastSessionResumed(list)
    }

    // Fixes: Autoplay and the saved queue not working when playback starts from a headset, a car or the widget
    @Test fun aCarThatPressesPlayOnAnEmptyPlayerPlaysTheSavedQueue() {
        val list = songs().also(::saveLastSession)
        car.connect()
        assertEquals("asked", car.send("car-play"))
        assertLastSessionResumed(list)
        // Android 15 can refuse the audio focus to the first press, which comes before the service
        // runs in the foreground. The next press, with the queue back, plays.
        await("the saved queue plays") {
            car.send("car-play")
            onMain { player.isPlaying }
        }
    }

    @Test fun theWidgetButtonOnAnEmptyPlayerPlaysTheSavedQueue() {
        val list = songs().also(::saveLastSession)
        // The same intent as the play button of the widget.
        context.startService(
            Intent(Intent.ACTION_MEDIA_BUTTON).setClass(context, PlaybackService::class.java)
                .putExtra(
                    Intent.EXTRA_KEY_EVENT,
                    KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                )
        )
        assertLastSessionResumed(list)
    }

    /** A song of TIDAL that was downloaded, so that it plays to its end from the device. */
    private fun downloaded() = song("2200403", "Autoplay Walk", "usb-dac-16-44.flac")

    /** A car presses play on a queue of one song, which plays to its end. */
    private fun playToTheEnd(song: Track) {
        instrumentation.runOnMainSync {
            player.setMediaItem(app.sources.unresolved(song))
            player.prepare()
        }
        car.connect()
        assertEquals("asked", car.send("car-play"))
        await("the song plays") { onMain { player.isPlaying } }
    }

    // Fixes: Autoplay and the saved queue not working when playback starts from a headset, a car or the widget
    @Test fun theEndOfAQueueGoesOnWithSimilarMusic() {
        val song = downloaded()
        tidal.radio.addAll(listOf(2200501, 2200502))
        playToTheEnd(song)
        await("the queue goes on with the radio of the last song") {
            ids() == listOf(song.id, "2200501", "2200502")
        }
        await("the music that follows is the one that plays") {
            onMain { player.currentMediaItemIndex >= 1 }
        }
    }

    @Test fun theEndOfAQueueGoesOnWithNothingWhileAutoplayIsOff() {
        app.settings.update { it.copy(autoplay = false) }
        tidal.radio.addAll(listOf(2200501, 2200502))
        playToTheEnd(downloaded())
        await("the player says why the queue stays") {
            app.debugLog.entries().any {
                it.at >= started && it.text.contains("autoplay skipped: autoplay is off")
            }
        }
        assertEquals(listOf("2200403"), ids())
        assertTrue("TIDAL was not asked for a radio", tidal.log.none { it.contains("/radio") })
    }
}
