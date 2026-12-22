package io.github.yyan115.opentune.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession

/**
 * The commands of the player that a controller gets, such as the notification, a car, a watch, an
 * assistant or the screen of the app.
 *
 * No controller may change the sound. Another speed or volume of the player alters the samples on
 * a bit-perfect connection, other audio attributes take the sound off the connection, and the
 * selection of the tracks can ask for audio offload or turn the sound off. The app has no control
 * for any of them, so the listener could neither see nor undo such a change. That holds with every
 * output, so the commands do not depend on the setting for bit-perfect output.
 *
 * Cars, watches and assistants need none of these commands. The volume keys of the phone and of a
 * watch change the volume of the device through Android and not through the player.
 */
@UnstableApi
val controllerCommands: Player.Commands =
    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().removeAll(
        Player.COMMAND_SET_SPEED_AND_PITCH,
        Player.COMMAND_SET_VOLUME,
        Player.COMMAND_SET_AUDIO_ATTRIBUTES,
        Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS
    ).build()
