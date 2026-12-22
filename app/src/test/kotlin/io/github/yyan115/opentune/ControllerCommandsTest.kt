package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.playback.controllerCommands
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The commands of the player that a car, a watch, an assistant and every other controller get.
 * Each command of the player library stands in one of two lists, so a command that a new version
 * of the library brings fails the test until somebody has decided whether it changes the sound.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ControllerCommandsTest {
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

    private fun codes(names: Set<String>) = names.map(commands::getValue).toSet()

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

    // Fixes: Speed or volume changed by another app on Bit-perfect USB output
    @Test fun aControllerGetsEveryCommandExceptThoseThatChangeTheSound() {
        val given = (0 until controllerCommands.size()).map(controllerCommands::get).toSet()
        assertEquals(codes(others), given)
    }
}
