package io.github.yyan115.opentune

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.net.Uri
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.playback.NowPlayingWidget
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The home screen widget, as the listener sees it, beside the player that it shows. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WidgetShowsThePlayerTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val server = promptServer()

    /** The server sends the song when this is open. */
    private val answer = CountDownLatch(1)
    private var widget = 0

    private val manager get() = AppWidgetManager.getInstance(stage.app)
    private val cover by lazy { File(stage.app.filesDir, "widget-artwork.png") }

    /** A picture on the device, as the cover of a song of the phone is one. */
    private val picture by lazy {
        File(stage.app.filesDir, "cover.png").also { file ->
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            file.outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Before fun holdTheAnswer() {
        val sound = Songs(stage.app.filesDir, count = 1, seconds = 30).file("song-0").readBytes()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                answer.await(30, TimeUnit.SECONDS)
                return MockResponse().setBody(Buffer().write(sound))
            }
        }
    }

    @After fun stopTheServer() {
        answer.countDown()
        server.shutdown()
    }

    private fun placeWidget() {
        widget = shadowOf(manager).createWidget(
            NowPlayingWidget::class.java,
            R.layout.widget_now_playing
        )
    }

    private fun shown(): View = shadowOf(manager).getViewFor(widget)

    private fun text(id: Int) = shown().findViewById<TextView>(id).text.toString()

    private fun picture(id: Int): Drawable = shown().findViewById<ImageView>(id).drawable

    /** What the button in the middle of the widget shows. */
    private fun sign() = when (val drawn = shadowOf(picture(R.id.widget_play)).createdFromResId) {
        R.drawable.ic_widget_pause -> "pause"
        R.drawable.ic_widget_play -> "play"
        else -> "drawable $drawn"
    }

    private fun showsACover() = picture(R.id.widget_artwork) is BitmapDrawable

    private fun covered(count: Int = 1) =
        stage.songs(count).map { it.copy(artwork = Uri.fromFile(picture).toString()) }

    private fun far() =
        Track("local:far", "Far", "Artist", localUri = server.url("/a.wav").toString())

    private fun untilTheSongLoads() = stage.until("the song loads") {
        stage.player.playWhenReady && stage.player.playbackState == Player.STATE_BUFFERING &&
            stage.model.state.value.playback.buffering
    }

    /** Another app speaks, such as a voice that gives directions, and the player waits for it. */
    private fun anotherAppSpeaks() {
        val audio = stage.app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val focus = checkNotNull(shadowOf(audio).lastAudioFocusRequest)
        focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    }

    // Fixes: Widget showing play while a song loads, although the press paused it
    @Test fun theWidgetShowsPauseWhileASongLoads() {
        placeWidget()
        stage.model.play(listOf(far()))
        untilTheSongLoads()
        stage.pass(200)
        assertEquals("Far", text(R.id.widget_title))
        assertEquals("pause", sign())
    }

    // Fixes the kind (table): Widget showing play while a song loads, although the press paused it
    @Test fun theWidgetShowsTheSignOfTheAppWhateverThePlayerDoes() {
        placeWidget()
        val moments = listOf<Pair<String, () -> Unit>>(
            "a song that loads" to {
                stage.model.play(listOf(far()))
                untilTheSongLoads()
            },
            "a press while it loads" to {
                stage.model.togglePlay()
                stage.until("the player is told to stop") { !stage.player.playWhenReady }
            },
            "a press on a song that loads and was stopped" to {
                stage.model.togglePlay()
                stage.until("the player is told to play") { stage.player.playWhenReady }
            },
            "a song that plays" to {
                answer.countDown()
                stage.until("the song plays") { stage.player.isPlaying }
            },
            "another app that speaks" to {
                anotherAppSpeaks()
                stage.until("the player waits") { !stage.player.isPlaying }
            },
            "a pause" to {
                stage.model.togglePlay()
                stage.until("the player pauses") { !stage.player.playWhenReady }
            },
            "the end of the queue" to {
                stage.model.togglePlay()
                stage.until("the song plays again") { stage.player.isPlaying }
                stage.player.seekTo(stage.player.duration - 200)
                stage.until("the queue ends") { stage.player.playbackState == Player.STATE_ENDED }
            }
        )
        for ((what, happen) in moments) {
            happen()
            stage.pass(200)
            val app = if (stage.model.state.value.playback.pauses) "pause" else "play"
            assertEquals(what, app, sign())
        }
    }

    // Fixes: Widget showing pause after the app was ended while it played
    // Fixes the kind (table): Widget showing pause after the app was ended while it played
    @Test fun theWidgetShowsPlayAfterTheAppWasEndedWhileItPlayed() {
        stage.end()
        // What a process leaves behind that Android ended while its song played.
        val left = stage.app.getSharedPreferences("widget", Context.MODE_PRIVATE).edit()
        assertTrue(
            left.putString("title", "Night Walk").putString("artist", "Artist")
                .putBoolean("playing", true).commit()
        )
        val drawn = listOf<Pair<String, () -> Unit>>(
            // Android asks for the widget again after a restart of the phone and after an update.
            "a widget that Android asks for" to { placeWidget() },
            "a widget that the app draws again" to { NowPlayingWidget.refresh(stage.app) }
        )
        for ((what, draw) in drawn) {
            draw()
            assertEquals(what, "Night Walk", text(R.id.widget_title))
            assertEquals(what, "play", sign())
        }
    }

    // Fixes: Last cover staying on the widget beside "Nothing playing"
    @Test fun aPlayerThatEndsLeavesNoCoverOnTheWidget() {
        placeWidget()
        stage.play(covered())
        stage.until("the widget shows the cover") { showsACover() }
        stage.end()
        assertEquals("Nothing playing", text(R.id.widget_artist))
        assertFalse("The cover of the last song stays", showsACover())
        assertFalse(cover.exists())
        assertEquals("play", sign())
    }

    // Fixes the kind (table): Last cover staying on the widget beside "Nothing playing"
    @Test fun aWidgetWithoutASongShowsNoCoverHoweverTheSongWent() {
        val ways = listOf<Pair<String, () -> Unit>>(
            "playback stopped" to { stage.model.stopPlayback() },
            "the queue cleared" to { stage.model.clearQueue() },
            "the only song removed" to { stage.model.removeQueue(0) },
            "the player ended" to { stage.end() }
        )
        placeWidget()
        for ((what, leave) in ways) {
            stage.play(covered())
            stage.until("$what: the widget shows the cover") { showsACover() }
            leave()
            stage.until("$what: nothing plays") { text(R.id.widget_artist) == "Nothing playing" }
            stage.pass(500)
            assertFalse("$what: the cover of the last song stays", showsACover())
        }
    }

    // Fixes: Cover of every song loaded for the widget while no widget was on the home screen
    // Fixes the kind (table): Cover of every song loaded for the widget while no widget was on the home screen
    @Test fun aCoverIsLoadedOnlyWhileAWidgetShowsIt() {
        stage.play(covered(3))
        for (song in 0..2) {
            stage.until("song $song plays") { stage.player.currentMediaItemIndex == song }
            stage.pass(500)
            assertFalse("The cover of song $song was loaded", cover.exists())
            if (song < 2) stage.model.next()
        }
        // A widget that is put on the home screen gets the cover of the song that plays.
        placeWidget()
        stage.until("the widget shows the cover") { showsACover() }
    }
}
