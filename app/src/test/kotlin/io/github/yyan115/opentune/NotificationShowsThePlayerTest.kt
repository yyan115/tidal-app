package io.github.yyan115.opentune

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The button of the media notification, beside the button of the app. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class NotificationShowsThePlayerTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val notes get() = shadowOf(
        stage.app.getSystemService(NotificationManager::class.java)
    ).allNotifications

    private fun buttons() = notes.lastOrNull { it.actions != null }?.actions.orEmpty()

    /** The words of the button in the middle, which plays or pauses. */
    private fun offers() = buttons().map { it.title.toString() }
        .single { it == "Play" || it == "Pause" }

    private fun focus(change: Int) {
        val audio = stage.app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        checkNotNull(shadowOf(audio).lastAudioFocusRequest).listener.onAudioFocusChange(change)
    }

    private fun anotherAppSpeaks() {
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        stage.until("the player waits") { !stage.player.isPlaying }
        stage.pass(500)
    }

    /** Taps the button of the notification that plays or pauses. */
    private fun tap() {
        var sent = shadowOf(stage.app).nextStartedService
        while (sent != null) sent = shadowOf(stage.app).nextStartedService
        val button = buttons().single { it.title.toString() in listOf("Play", "Pause") }
        button.actionIntent.send()
        stage.start(checkNotNull(shadowOf(stage.app).nextStartedService))
    }

    // Fixes: Notification offering Play while another app speaks, although its button paused
    @Test fun theNotificationOffersPauseWhileAnotherAppSpeaks() {
        stage.play(stage.songs(2))
        stage.pass(500)
        anotherAppSpeaks()
        // The notification is drawn again at a change, such as a song that is added.
        stage.model.queue(stage.songs(3)[2])
        stage.pass(1_000)
        assertEquals("Pause", offers())
        tap()
        stage.until("the player is told to stop") { !stage.player.playWhenReady }
        focus(AudioManager.AUDIOFOCUS_GAIN)
        stage.pass(1_000)
        assertFalse(stage.player.isPlaying)
    }

    // Fixes the kind (table): Notification offering Play while another app speaks, although its button paused
    @Test fun theNotificationShowsTheSignOfTheAppWhateverThePlayerDoes() {
        stage.play(stage.songs(2))
        val moments = listOf<Pair<String, () -> Unit>>(
            "a song that plays" to {},
            "another app that speaks" to { anotherAppSpeaks() },
            "a repeat turned on meanwhile" to { stage.model.toggleRepeat() },
            "a song added meanwhile" to { stage.model.queue(stage.songs(3)[2]) },
            "the other app done" to {
                focus(AudioManager.AUDIOFOCUS_GAIN)
                stage.until("the song plays again") { stage.player.isPlaying }
            },
            "a pause" to { stage.model.togglePlay() },
            "a call during the pause" to { focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) },
            "a press of play in the call" to { stage.model.togglePlay() }
        )
        for ((what, happen) in moments) {
            happen()
            stage.pass(1_000)
            val app = if (stage.model.state.value.playback.pauses) "Pause" else "Play"
            assertEquals(what, app, offers())
        }
        assertTrue(stage.player.playWhenReady)
    }
}
