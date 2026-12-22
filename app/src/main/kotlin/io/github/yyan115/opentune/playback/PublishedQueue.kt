package io.github.yyan115.opentune.playback

import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommands

/**
 * Decides whether the media session shows the queue to other apps, such as a car, a watch and the
 * media controls of Android.
 *
 * Media3 gives Android the whole queue again at every change of the queue and of the song, on the
 * main thread, and it has no way to give a part of it. A queue of thousands of songs held up the
 * screen on Android 10. The guide of Android asks for a queue "of reasonable size". A queue of more
 * than [MAX_SONGS] songs is therefore not shown to other apps. They still show the song that plays
 * and its cover, and play, pause, next, previous and the position work as before. The app shows its
 * own queue at every length.
 *
 * [commands] are the session commands of a controller, which a change of its player commands sets
 * again.
 */
@UnstableApi
class PublishedQueue(private val player: Player, private val commands: SessionCommands) :
    Player.Listener {
    /** The session that shows the queue, from the moment it is built. */
    var session: MediaSession? = null
    private var shown = true

    private fun fits(timeline: Timeline) = timeline.windowCount <= MAX_SONGS

    /** What [controller] may do with the player at the length that the queue has now. */
    fun commandsOf(session: MediaSession, controller: MediaSession.ControllerInfo) =
        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().removeIf(
            Player.COMMAND_GET_TIMELINE,
            isOutside(session, controller) && !fits(player.currentTimeline)
        ).build()

    // Android gets the queue under the commands of the notification, which belongs to the app.
    private fun isOutside(session: MediaSession, controller: MediaSession.ControllerInfo) =
        session.isMediaNotificationController(controller) ||
            controller.uid != android.os.Process.myUid()

    // The player tells this listener before its session, because it was added first. The session
    // then finds the commands that fit the new queue and does not give out one that is too long.
    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (fits(timeline) == shown) return
        shown = fits(timeline)
        val session = session ?: return
        session.connectedControllers.filter { isOutside(session, it) }.forEach {
            session.setAvailableCommands(it, commands, commandsOf(session, it))
        }
    }

    companion object {
        const val MAX_SONGS = 500
    }
}
