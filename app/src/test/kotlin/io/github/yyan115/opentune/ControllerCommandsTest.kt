package io.github.yyan115.opentune

import android.content.Context
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.PlaybackCommands
import java.lang.reflect.Modifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * The commands of the player that a car, a watch, a Bluetooth device, an assistant and every other
 * controller get. Each command of the player library stands in one of two lists, so a command that
 * a new version of the library brings fails the test until somebody has decided whether it changes
 * the sound.
 */
@UnstableApi
class ControllerCommandsTest : PlayerBase() {
    private val sound = setOf(
        "SET_SPEED_AND_PITCH",
        "SET_VOLUME",
        "SET_AUDIO_ATTRIBUTES",
        "SET_TRACK_SELECTION_PARAMETERS"
    )
    private val others = setOf(
        "PLAY_PAUSE",
        "PREPARE",
        "STOP",
        "RELEASE",
        "SEEK_TO_DEFAULT_POSITION",
        "SEEK_IN_CURRENT_MEDIA_ITEM",
        "SEEK_TO_PREVIOUS_MEDIA_ITEM",
        "SEEK_TO_PREVIOUS",
        "SEEK_TO_NEXT_MEDIA_ITEM",
        "SEEK_TO_NEXT",
        "SEEK_TO_MEDIA_ITEM",
        "SEEK_BACK",
        "SEEK_FORWARD",
        "SET_SHUFFLE_MODE",
        "SET_REPEAT_MODE",
        "GET_CURRENT_MEDIA_ITEM",
        "GET_TIMELINE",
        "GET_METADATA",
        "SET_PLAYLIST_METADATA",
        "SET_MEDIA_ITEM",
        "CHANGE_MEDIA_ITEMS",
        "GET_AUDIO_ATTRIBUTES",
        "GET_VOLUME",
        // The volume of the device is the one of the volume keys.
        "GET_DEVICE_VOLUME",
        "SET_DEVICE_VOLUME",
        "SET_DEVICE_VOLUME_WITH_FLAGS",
        "ADJUST_DEVICE_VOLUME",
        "ADJUST_DEVICE_VOLUME_WITH_FLAGS",
        "SET_VIDEO_SURFACE",
        "GET_TEXT",
        "GET_TRACKS"
    )

    /** Every command of the player library by its name. Some have an earlier name as well. */
    private val commands = Player::class.java.fields.filter {
        Modifier.isStatic(it.modifiers) && it.name.startsWith("COMMAND_")
    }.associate { it.name.removePrefix("COMMAND_") to it.getInt(null) } - "INVALID"

    /** Every call of a controller that asks for another sound. */
    private val calls: Map<String, (Player) -> Unit> = mapOf(
        "speed" to { it.setPlaybackSpeed(1.5f) },
        "slow speed" to { it.setPlaybackSpeed(0.5f) },
        "pitch" to { it.playbackParameters = PlaybackParameters(1f, 1.2f) },
        "volume" to { it.volume = 0.5f },
        "mute" to { it.mute() },
        "audio attributes" to {
            it.setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build(),
                false
            )
        },
        "tracks" to {
            it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        }
    )

    private var session: MediaSession? = null
    private var controller: MediaController? = null

    @After fun releaseSession() {
        controller?.release()
        session?.release()
    }

    private fun codes(names: Set<String>) = names.map(commands::getValue).toSet()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** A controller of another app with the commands that the service gives it. */
    private fun connect(): MediaController {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val opened = MediaSession.Builder(context, h.player).setCallback(
            object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ) = MediaSession.ConnectionResult.AcceptedResultBuilder()
                    .setAvailablePlayerCommands(PlaybackCommands.ofThePlayer).build()
            }
        ).build().also { session = it }
        val connecting = MediaController.Builder(context, opened.token).buildAsync()
        while (!connecting.isDone) idle()
        return connecting.get().also { controller = it }
    }

    /** What the player does with the samples: speed and pitch, volume, use and tracks. */
    private fun heard() = listOf(
        h.player.playbackParameters,
        h.player.volume,
        h.player.audioAttributes,
        h.player.trackSelectionParameters
    )

    @Test fun everyCommandOfTheLibraryIsDecided() {
        val decided = codes(sound) + codes(others)
        assertEquals(
            "Commands that stand in no list of this test",
            emptySet<String>(),
            commands.filterValues { it !in decided }.keys
        )
        val both = codes(sound) intersect codes(others)
        assertEquals("Commands in both lists", emptySet<Int>(), both)
    }

    @Test fun aControllerGetsEveryCommandExceptThoseThatChangeTheSound() {
        val given = PlaybackCommands.ofThePlayer
        assertEquals(codes(others), (0 until given.size()).map(given::get).toSet())
    }

    // Fixes the kind (table): Playback speed or player volume changed by another app
    @Test fun noCallOfAControllerChangesTheSound() {
        h.setQueue(listOf(song(0), song(1)))
        h.settle()
        val before = heard()
        assertEquals(PlaybackParameters.DEFAULT, h.player.playbackParameters)
        assertEquals(1f, h.player.volume)
        val controller = connect()
        for ((name, call) in calls) {
            call(controller)
            idle()
            assertEquals("After the command for the $name", before, heard())
        }
        // The same controller still plays and goes on, so the commands above did reach the session.
        assertFalse(h.player.playWhenReady)
        controller.play()
        controller.seekToNext()
        idle()
        assertTrue("Play of the controller", h.player.playWhenReady)
        assertEquals("Next of the controller", 1, h.player.currentMediaItemIndex)
    }

    /** The calls of this test do change the sound of a player that nobody guards. */
    @Test fun everyCallChangesThePlayerWhenItIsAllowed() {
        for ((name, call) in calls) {
            val before = heard()
            call(h.player)
            assertFalse("The command for the $name changes nothing", before == heard())
        }
    }
}
