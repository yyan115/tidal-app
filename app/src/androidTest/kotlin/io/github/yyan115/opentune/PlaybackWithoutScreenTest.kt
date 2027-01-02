package io.github.yyan115.opentune

import android.app.NotificationManager
import android.content.ComponentName
import android.media.AudioManager
import android.net.Uri
import android.widget.FrameLayout
import android.widget.ImageButton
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
import io.github.yyan115.opentune.playback.NowPlayingWidget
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
 * Android 15 and later refuse the audio focus to an app with no screen and no foreground service,
 * and a song that starts then pauses at once. So each test sends one press and no more, and the
 * song has to play and to be heard after it. The script check_first_press.sh sends the same
 * presses from outside the app, with the process of the app ended before each of them.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackWithoutScreenTest {
    private companion object {
        /** More than the time in which Android ends an app that has not kept its promise. */
        const val PROMISE_MS = 15_000L
    }

    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule(order = -1)
    val outputs = AndroidOutputs()

    @get:Rule(order = 0)
    val car = CompanionApp()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private lateinit var player: MediaController
    private lateinit var settingsBefore: Settings
    private var started = 0L

    @Before fun connect() {
        started = System.currentTimeMillis()
        settingsBefore = app.settings.state.value
        app.settings.update { it.copy(offline = false, autoplay = true) }
        player = connected()
    }

    private fun connected() = MediaController.Builder(
        context,
        SessionToken(context, ComponentName(context, PlaybackService::class.java))
    ).buildAsync().get(20, TimeUnit.SECONDS)

    @After fun disconnect() {
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
        }
        instrumentation.runOnMainSync { player.release() }
        app.settings.update { settingsBefore }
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
        instrumentation.context.assets.open(asset).use { it.copyTo(file.outputStream()) }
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
            .clear().putString(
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

    /**
     * The one press that a test sent was enough: the song plays, it goes on, and Android plays the
     * sound. A song that Android refused the audio focus pauses before it is heard. A test that
     * played a song before the press gives the number of the outputs that were [opened] until then.
     */
    private fun assertPlaysAfterOnePress(opened: Int = 0) {
        await("the song plays after one press") { onMain { player.isPlaying } }
        await("the song goes on") {
            onMain { player.isPlaying } && outputs.opened > opened && outputs.playedMs() >= 1_000
        }
        assertTrue(
            "Android plays the sound",
            context.getSystemService(AudioManager::class.java).isMusicActive
        )
    }

    // Fixes: Play on a headset or the widget doing nothing or needing two presses
    @Test fun aPlayRequestOnAnEmptyPlayerPlaysTheSavedQueue() {
        val list = songs().also(::saveLastSession)
        instrumentation.runOnMainSync { player.play() }
        assertLastSessionResumed(list)
        assertPlaysAfterOnePress()
    }

    // Fixes: Autoplay and the saved queue not working when playback starts from a headset, a car or the widget
    // Fixes: Play on a headset or the widget doing nothing or needing two presses
    @Test fun aCarThatPressesPlayOnAnEmptyPlayerPlaysTheSavedQueue() {
        val list = songs().also(::saveLastSession)
        car.connect()
        assertEquals("asked", car.send("car-play"))
        assertLastSessionResumed(list)
        assertPlaysAfterOnePress()
    }

    /** Presses the button that Android builds on the home screen from the views of the widget. */
    private fun pressPlayOnTheWidget() = instrumentation.runOnMainSync {
        NowPlayingWidget.views(context).apply(context, FrameLayout(context))
            .findViewById<ImageButton>(R.id.widget_play).performClick()
    }

    // Fixes: Play on a headset or the widget doing nothing or needing two presses
    @Test fun theWidgetButtonOnAnEmptyPlayerPlaysTheSavedQueue() {
        val list = songs().also(::saveLastSession)
        pressPlayOnTheWidget()
        assertLastSessionResumed(list)
        assertPlaysAfterOnePress()
    }

    // Fixes: Play on a headset or the widget doing nothing or needing two presses
    @Test fun aHeadsetButtonOnAnEmptyPlayerPlaysTheSavedQueue() {
        // Android sends the button to the app that was heard last, so this app plays a song first.
        // The queue is emptied while the song plays, and the player then still wants to play.
        playToTheEnd(downloaded())
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
        }
        await("the player is empty") { ids().isEmpty() }
        await("the empty queue is saved") { savedQueue() == "[]" }
        val list = songs().also(::saveLastSession)
        val opened = outputs.opened
        // A key of the shell goes to the window that has the focus, and this test has no screen.
        assertEquals("pressed", car.send("headset"))
        assertLastSessionResumed(list)
        assertPlaysAfterOnePress(opened)
    }

    // Fixes: Play on a headset or the widget doing nothing or needing two presses
    @Test fun theWidgetButtonAfterTheEndOfTheQueuePlaysTheSongAgain() {
        app.settings.update { it.copy(autoplay = false) }
        playToTheEnd(downloaded())
        // The player still wants to play at the end of its queue, and the widget shows play.
        await("the queue ends") { onMain { player.playbackState == Player.STATE_ENDED } }
        val opened = outputs.opened
        pressPlayOnTheWidget()
        assertPlaysAfterOnePress(opened)
    }

    /**
     * The press starts the service with the promise that it moves to the foreground. With nothing
     * to play it moves there and ends at once, and Android ends an app that ends it without the
     * move. Android 10 to 13 keep the type of the foreground of a service that has left it, so
     * only there can a service take itself for one that is in the foreground.
     */
    @Test fun theWidgetButtonAfterTheQueueWasEmptiedLeavesTheAppRunning() {
        instrumentation.runOnMainSync {
            player.setMediaItem(app.sources.unresolved(downloaded()))
            player.prepare()
            player.play()
        }
        await("the song plays") { onMain { player.isPlaying } }
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
        }
        await("the player is empty") { ids().isEmpty() }
        await("the empty queue is saved") { savedQueue() == "[]" }
        await("the player left the foreground") {
            context.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty()
        }
        // With no screen bound to it, the service ends as soon as it asks to, and the app with it
        // when the promise is still open.
        instrumentation.runOnMainSync { player.release() }

        pressPlayOnTheWidget()

        Thread.sleep(PROMISE_MS)
        player = connected()
        assertEquals("The press started nothing", emptyList<String>(), ids())
    }

    private fun savedQueue() = context
        .getSharedPreferences("playback", android.content.Context.MODE_PRIVATE)
        .getString("queue", null)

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
        val assets = instrumentation.context.assets
        val stream = FlacStream(assets.open("night-walk.flac").use { it.readBytes() })
        tidal.manifestFor = { id -> stream.manifest(tidal.audioAddress + id + "/") }
        tidal.audio += stream.files()
        tidal.radio.addAll(listOf(2200501, 2200502))
        val opened = outputs.opened
        playToTheEnd(song)
        await("the queue goes on with the radio of the last song") {
            ids() == listOf(song.id, "2200501", "2200502")
        }
        // The first song has one output, and the song of the radio that follows it the next.
        await("the music that follows is the one that is heard") {
            onMain { player.currentMediaItemIndex >= 1 && player.isPlaying } &&
                outputs.opened >= opened + 2 && outputs.playedMs() >= 500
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
