package io.github.yyan115.opentune

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import java.io.File
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.util.ReflectionHelpers

/**
 * The player of the service with a song whose server does not answer, and what Android tells it
 * meanwhile: another app plays, or a USB device comes.
 */
// The value of AudioPort.ROLE_SINK.
private const val ROLE_OF_AN_OUTPUT = 2

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StoppedSongTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val server = promptServer()

    /** Whether the server sends the song. Until then it answers that it is busy. */
    @Volatile private var answers = false
    private val audio get() = shadowOf(stage.app.getSystemService(AudioManager::class.java))

    @Before fun answerThatTheServerIsBusy() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if (answers) {
                MockResponse().setBody(Buffer().write(sound))
            } else {
                MockResponse().setResponseCode(503)
            }
        }
    }

    @After fun stopTheServer() {
        stage.app.settings.update { it.copy(bitPerfect = false) }
        server.shutdown()
    }

    private val sound by lazy {
        Songs(stage.app.filesDir, count = 1, seconds = 30).file("song-0").readBytes()
    }

    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

    private val allTries = RetryBackoff.DEFAULT_WAITS.sum() + 5_000

    /** Another app begins to play media, which Android tells to the apps that ask. */
    private fun anotherAppPlays() = audio.setActivePlaybackConfigurationsFor(listOf(media), true)

    private fun stoppedByTheServer() {
        val song = Track("local:far", "Far", "Artist", localUri = server.url("/a.wav").toString())
        stage.model.play(listOf(song))
        stage.until("the song waits for its server") { stage.player.playerError != null }
    }

    // Fixes: Music starting over another app after a lost connection
    @Test fun aSongThatWaitsForItsServerDoesNotStartWhileAnotherAppPlays() {
        stoppedByTheServer()
        anotherAppPlays()
        answers = true
        stage.pass(allTries)
        assertFalse(stage.player.playWhenReady)
        assertFalse(stage.player.isPlaying)
    }

    @Test fun aSongStaysPausedWhenTheOtherAppStoppedBeforeTheNextTry() {
        stoppedByTheServer()
        anotherAppPlays()
        stage.pass(100)
        audio.setActivePlaybackConfigurationsFor(emptyList(), true)
        answers = true
        stage.pass(allTries)
        assertFalse(stage.player.playWhenReady)
        assertFalse(stage.player.isPlaying)
    }

    @Test fun aSongThatWaitsForItsServerPlaysWhenItAnswers() {
        stoppedByTheServer()
        answers = true
        stage.until("the song plays") { stage.player.isPlaying }
    }

    /** What the text to speech of Android and a navigation voice without attributes play. */
    private val speech = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun anotherAppSpeaks() = audio.setActivePlaybackConfigurationsFor(listOf(speech), true)

    private fun noOtherAppPlays() = audio.setActivePlaybackConfigurationsFor(emptyList(), true)

    private fun theNetworkReturns() {
        val connectivity = stage.app.getSystemService(ConnectivityManager::class.java)
        shadowOf(connectivity).networkCallbacks.toList().forEach {
            it.onAvailable(ShadowNetwork.newInstance(1))
        }
    }

    @Test fun aShortSpokenPromptLeavesTheSongWaiting() {
        stoppedByTheServer()
        anotherAppSpeaks()
        answers = true
        stage.pass(5_000)
        theNetworkReturns()
        stage.pass(5_000)
        assertFalse("The song starts over the prompt", stage.player.isPlaying)
        noOtherAppPlays()
        stage.until("the song plays") { stage.player.isPlaying }
    }

    @Test fun speechThatGoesOnTakesThePlaceOfTheMusic() {
        stoppedByTheServer()
        anotherAppSpeaks()
        stage.pass(35_000)
        noOtherAppPlays()
        answers = true
        stage.pass(allTries)
        assertFalse(stage.player.playWhenReady)
        assertFalse(stage.player.isPlaying)
    }

    /** A queue of a song on the device that plays for three seconds, and then the far one. */
    private fun playTowardsTheServer() {
        val near = File(stage.app.filesDir, "near").apply { mkdirs() }
        val first = Track(
            "local:near",
            "Near",
            "Artist",
            localUri = Uri.fromFile(Songs(near, count = 1, seconds = 3).file("song-0")).toString()
        )
        val far = Track("local:far", "Far", "Artist", localUri = server.url("/a.wav").toString())
        stage.model.play(listOf(first, far))
        stage.until("the first song plays") { stage.player.isPlaying }
    }

    // A game or a rain noise can play as media beside the music and take no audio focus.
    @Test fun aSoundThatPlayedBesideTheMusicLeavesTheSongWaiting() {
        playTowardsTheServer()
        anotherAppPlays()
        stage.until("the song waits for its server") { stage.player.playerError != null }
        stage.pass(100)
        assertEquals("The wish to play is gone", true, stage.player.playWhenReady)
        answers = true
        stage.until("the song plays") { stage.player.isPlaying }
        assertEquals(1, stage.player.currentMediaItemIndex)
    }

    @Test fun anAppThatBeginsAfterTheStopKeepsTheSongSilentBesideAnotherSound() {
        playTowardsTheServer()
        anotherAppPlays()
        stage.until("the song waits for its server") { stage.player.playerError != null }
        audio.setActivePlaybackConfigurationsFor(listOf(media, media), true)
        answers = true
        stage.pass(allTries)
        assertFalse(stage.player.playWhenReady)
        assertFalse(stage.player.isPlaying)
    }

    @Test fun theSoundOfAGameOrARouteLeavesTheSongWaiting() {
        stoppedByTheServer()
        val others = listOf(
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
            AudioAttributes.USAGE_NOTIFICATION
        ).map { AudioAttributes.Builder().setUsage(it).build() }
        audio.setActivePlaybackConfigurationsFor(others, true)
        stage.pass(100)
        assertEquals(true, stage.player.playWhenReady)
    }

    // Fixes: Music starting over another app after a lost connection
    @Test
    fun aUsbDeviceDoesNotStartASongThatStoppedOnAnError() {
        stage.app.settings.update { it.copy(bitPerfect = true) }
        stoppedByTheServer()
        val dac = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_USB_DEVICE)
            .build()
        // The builder of Robolectric makes an input, and a DAC is an output.
        val port = ReflectionHelpers.getField<Any>(dac, "mPort")
        ReflectionHelpers.setField(port, "mRole", ROLE_OF_AN_OUTPUT)
        listOf("mSamplingRates", "mChannelMasks", "mChannelIndexMasks", "mFormats")
            .forEach { ReflectionHelpers.setField(port, it, IntArray(0)) }
        assertTrue(dac.isSink)
        audio.addOutputDevice(dac, true)
        stage.pass(100)
        assertNotNull(stage.player.playerError)
        assertEquals(Player.STATE_IDLE, stage.player.playbackState)
        assertFalse(stage.player.isPlaying)
    }
}
