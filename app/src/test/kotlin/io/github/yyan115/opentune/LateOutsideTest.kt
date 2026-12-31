package io.github.yyan115.opentune

import android.content.Intent
import android.media.AudioManager
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * A radio that was asked for and is still on its way, while the listener or Android stops the music
 * or chooses something else outside the screens of the app: in the controls of Android, on a
 * headset or in a car, or by unplugging the headphones.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LateOutsideTest {
    @get:Rule val h = ServiceStage()

    private val tidal = PageStage(total = 3)

    /** What the listener hears once the radio has had its answer. */
    private enum class Heard { RADIO, SILENCE, SONGS_BEFORE }

    private class Meanwhile(
        val what: String,
        val heard: Heard,
        /** Whether the listener paused before they asked for the radio. */
        val paused: Boolean = false,
        val act: () -> Unit
    )

    private val songs by lazy { h.songs(3) }

    private fun meanwhile() = listOf(
        Meanwhile("nothing", Heard.RADIO) {},
        // A skip on the screen of the app keeps the list on its way, and so does one outside.
        Meanwhile("next in a car", Heard.RADIO) { h.controller().seekToNext() },
        Meanwhile("pause in the controls of Android", Heard.SILENCE) { h.controller().pause() },
        Meanwhile("stop on a watch", Heard.SILENCE) { h.controller().stop() },
        Meanwhile("headphones unplugged", Heard.SILENCE) {
            h.app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        },
        Meanwhile("another app takes the sound", Heard.SILENCE) {
            val manager = h.app.getSystemService(AudioManager::class.java)
            val request = shadowOf(manager).lastAudioFocusRequest
            checkNotNull(request.listener).onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        },
        Meanwhile("the sleep timer ends", Heard.SILENCE) {
            h.model.setSleepTimer(1)
            h.pass(61_000)
        },
        Meanwhile("play on a headset", Heard.SONGS_BEFORE, paused = true) {
            h.controller().play()
        },
        Meanwhile("a song picked in a car", Heard.SONGS_BEFORE) {
            h.app.library.played(songs[2])
            val car = h.browser()
            car.setMediaItem(MediaItem.Builder().setMediaId("in:recent|${songs[2].id}").build())
            car.prepare()
            car.play()
        },
        Meanwhile("a video opened", Heard.SONGS_BEFORE) {
            h.model.open(Release("5", "Live", "Artist", type = ReleaseType.VIDEO))
        }
    )

    private fun settle() {
        val work = ReflectionHelpers.getField<Any>(h.model, "work")
        h.until("the answer is taken") {
            ReflectionHelpers.getField<Job>(work, "jobs").children.none { it.isActive }
        }
        h.pass(500)
    }

    private fun heardAfter(meanwhile: Meanwhile): Heard {
        h.play(songs)
        if (meanwhile.paused) {
            h.model.togglePlay()
            h.until("the song is paused") { !h.player.playWhenReady }
        }
        val asked = CountDownLatch(1)
        val held = CountDownLatch(1)
        tidal.gate = { path ->
            if (path.endsWith("/radio") && asked.count > 0) {
                asked.countDown()
                val _ = held.await(30, TimeUnit.SECONDS)
            }
        }
        h.model.playArtistRadio("1")
        h.until("the radio is asked for") { asked.count == 0L }
        meanwhile.act()
        h.pass(500)
        held.countDown()
        settle()
        val radio = h.queue.none { id -> songs.any { it.id == id } }
        return when {
            !h.player.playWhenReady -> Heard.SILENCE
            radio -> Heard.RADIO
            else -> Heard.SONGS_BEFORE
        }
    }

    // Fixes: Music starting after a pause when a radio or a list arrived late
    // Fixes the kind (table): Music starting after a pause when a radio or a list arrived late
    @Test fun aListOnItsWayStaysSilentAfterAStopOrAChoiceOutsideTheApp() {
        tidal.connect(player = true)
        val cases = meanwhile()
        assertEquals(
            cases.map { it.what to it.heard },
            cases.map { it.what to heardAfter(it) }
        )
    }
}
