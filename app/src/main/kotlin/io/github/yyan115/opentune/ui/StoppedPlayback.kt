package io.github.yyan115.opentune.ui

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.ProtectedStreamException
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.playback.PlaybackFailures
import io.github.yyan115.opentune.problemText

/**
 * What the screen says about a player that stopped on an error: [message], or null when another
 * message says why, and whether the connection was lost.
 */
class StoppedPlayback(val noConnection: Boolean, val message: String?)

/** What to say after [error]. [isFile] says whether the song is a file of the device. */
@OptIn(UnstableApi::class)
fun OpenTuneApp.stoppedPlayback(error: PlaybackException, isFile: Boolean): StoppedPlayback {
    val cause = error.causes.last()
    val unreadable = isFile && PlaybackFailures.isUnreadableFile(error)
    val noConnection = !unreadable && PlaybackFailures.isNoConnection(error)
    val message = when {
        // A bit-perfect output that cannot play has its own message, which names the cause. The
        // general line would blame the connection.
        outputStopped.value != null -> null

        unreadable -> getString(R.string.error_file_unreadable)

        noConnection -> getString(R.string.error_no_connection)

        cause is ServiceException || cause is ProtectedStreamException -> problemText(cause)

        else -> getString(R.string.error_playback_stopped)
    }
    return StoppedPlayback(noConnection, message)
}
