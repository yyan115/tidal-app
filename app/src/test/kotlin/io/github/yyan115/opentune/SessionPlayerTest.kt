package io.github.yyan115.opentune

import android.content.Context
import android.media.AudioManager
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.SessionPlayer
import io.github.yyan115.opentune.playback.restore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * One press of play on a headset, in a car or on the widget is enough. The audio system stands in
 * for Android 15 and later: it refuses the audio focus until the service is in the foreground.
 */
@UnstableApi
class SessionPlayerTest : PlayerBase() {
    private val audio = shadowOf(
        ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(AudioManager::class.java)
    )
    private val shown = mutableListOf<String>()
    private var reads = 0
    private var pressesWithoutQueue = 0
    private val gate = CompletableDeferred<Unit>()

    /** The player of the session. The saved queue is read once [gate] opens. */
    private fun sessionPlayer(): SessionPlayer {
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        return SessionPlayer(
            h.player,
            CoroutineScope(Dispatchers.Unconfined),
            restoreQueue = {
                reads++
                gate.await()
                h.saved()?.let { saved ->
                    h.player.restore(saved, saved.tracks.map { h.item(it) })
                }
            },
            beforePlaying = { item: MediaItem ->
                shown += item.mediaId
                audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            },
            nothingToPlay = { pressesWithoutQueue++ },
            stopped = h.recovery::stopped
        )
    }

    /** The queue of the last session: two songs, stopped in the second one. */
    private fun saveLastSession() {
        h.setQueue(listOf(song(0), song(1)), index = 1, positionMs = 1_000)
        h.save()
        h.player.stop()
        h.player.clearMediaItems()
        h.settle()
    }

    // Fixes: Play on a headset or the widget doing nothing or needing two presses
    @Test fun theServiceIsInTheForegroundBeforeThePlayerAsksForTheAudioFocus() {
        val session = sessionPlayer()
        h.setQueue(listOf(song(0)))
        h.settle()
        h.player.play()
        h.settle()
        assertFalse("Android refuses a player in the background", h.player.playWhenReady)

        session.play()
        h.settle()
        assertTrue("One press plays", h.player.isPlaying)
        assertEquals(listOf(song(0).id), shown)
    }

    // Fixes: Play on a headset or the widget doing nothing or needing two presses
    @Test fun theButtonOfAHeadsetBringsTheSavedQueueBackAndPlaysIt() {
        saveLastSession()
        gate.complete(Unit)
        // Media3 does this with the button of play and pause of a headset.
        Util.handlePlayPauseButtonAction(sessionPlayer())
        h.settle()
        assertEquals(listOf(song(0).id, song(1).id), ids())
        assertTrue("One press plays", h.player.isPlaying)
        assertEquals(1, h.player.currentMediaItemIndex)
        assertTrue(h.player.currentPosition >= 1_000)
    }

    /** What Media3 does for a car: it brings the queue back into an empty player, and plays. */
    private fun SessionPlayer.playRequest() {
        if (mediaItemCount == 0) {
            val saved = checkNotNull(h.saved())
            setMediaItems(saved.tracks.map { h.item(it) }, saved.index, saved.positionMs)
        }
        Util.handlePlayButtonAction(this)
    }

    // Fixes the kind (table): Play on a headset or the widget doing nothing or needing two presses
    @Test fun onePressPlaysInEveryStateOfThePlayerAndFromEveryButton() {
        val states = mapOf<String, () -> Unit>(
            "new and empty" to {},
            "emptied while it played" to {
                h.setQueue(listOf(song(0)))
                h.player.play()
                h.settle()
                h.player.stop()
                h.player.clearMediaItems()
            },
            "with the queue that the screen brought back" to {
                h.saved()?.let { saved ->
                    h.player.restore(saved, saved.tracks.map { h.item(it) })
                }
            },
            "paused" to { h.setQueue(listOf(song(0), song(1))) },
            "at the end of its queue" to {
                h.setQueue(listOf(song(0)))
                h.player.play()
                h.settle()
                h.idle(10_000)
                assertEquals(Player.STATE_ENDED, h.player.playbackState)
            }
        )
        val buttons = mapOf<String, SessionPlayer.() -> Unit>(
            "a car" to { playRequest() },
            "a headset" to {
                beforePlayPauseButton()
                Util.handlePlayPauseButtonAction(this)
            },
            // Media3 decides by the wish to play alone.
            "the widget" to {
                beforePlayPauseButton()
                if (playWhenReady) pause() else playRequest()
            }
        )
        gate.complete(Unit)
        states.forEach { (state, prepare) ->
            buttons.forEach { (button, press) ->
                audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                h.player.pause()
                saveLastSession()
                prepare()
                h.settle()
                sessionPlayer().press()
                h.settle()
                assertTrue("One press from $button on a player $state", h.player.isPlaying)
            }
        }
    }

    @Test fun aPressOfTheWidgetThatPausesMovesTheServiceToTheForeground() {
        h.setQueue(listOf(song(0)))
        h.player.play()
        h.settle()
        val session = sessionPlayer()
        session.beforePlayPauseButton()
        assertEquals(listOf(song(0).id), shown)
        assertTrue("Media3 reads the press as a pause", session.playWhenReady)
    }

    @Test fun aSecondPressWhileTheQueueIsReadReadsItOnce() {
        saveLastSession()
        val session = sessionPlayer()
        session.play()
        session.play()
        gate.complete(Unit)
        h.settle()
        assertEquals(1, reads)
        assertTrue(h.player.isPlaying)
    }

    @Test fun aPauseWhileTheQueueIsReadKeepsThePlayerSilentAndIsReported() {
        listOf<Player.() -> Unit>(
            { pause() },
            { playWhenReady = false },
            { stop() }
        ).forEachIndexed { number, silence ->
            saveLastSession()
            val session = sessionPlayer()
            session.play()
            session.silence()
            h.settle()
            assertFalse(h.player.playWhenReady)
            assertEquals("The service hears of it", number + 1, pressesWithoutQueue)
        }
        gate.complete(Unit)
        h.settle()
        assertFalse("The queue does not play later", h.player.playWhenReady)
        assertEquals(emptyList<String>(), ids())
    }

    // The button of a headset starts the service with the promise that it moves to the foreground,
    // and Android ends an app that breaks the promise. So the service has to hear of each press
    // that plays nothing.
    // Fixes: Crash after a press of Play on a headset with no saved queue
    // Fixes the kind (table): Crash after a press of Play on a headset with no saved queue
    @Test fun aPressWithNothingToPlayIsReportedFromEveryButton() {
        gate.complete(Unit)
        h.preferences.edit().clear().commit()
        listOf<SessionPlayer.() -> Unit>(
            { play() },
            { Util.handlePlayButtonAction(this) },
            { Util.handlePlayPauseButtonAction(this) }
        ).forEachIndexed { number, press ->
            sessionPlayer().press()
            h.settle()
            assertEquals(number + 1, pressesWithoutQueue)
            assertFalse("The player does not wait to play a later queue", h.player.playWhenReady)
        }
        assertEquals(emptyList<String>(), shown)
    }

    @Test fun aPlayerThatIsNotPreparedStaysOutOfTheForeground() {
        val session = sessionPlayer()
        h.player.setMediaItems(listOf(h.item(song(0))))
        session.play()
        assertEquals(emptyList<String>(), shown)
        assertTrue(h.player.playWhenReady)
    }
}
