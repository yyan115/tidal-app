package io.github.yyan115.opentune

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackCommands
import io.github.yyan115.opentune.playback.PublishedQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaSession

/** The media session of Android. It writes down what the player hands to other apps. */
@Implements(android.media.session.MediaSession::class)
class RecordedMediaSession : ShadowMediaSession() {
    @Implementation
    fun setQueue(queue: MutableList<android.media.session.MediaSession.QueueItem>?) {
        queues += queue?.size
    }

    @Implementation
    fun setMetadata(metadata: android.media.MediaMetadata?) {
        title = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
    }

    companion object {
        /** The number of songs of each queue that was handed over, or null for no queue. */
        val queues = mutableListOf<Int?>()
        var title: String? = null
    }
}

/**
 * What other apps see of the queue. The media session of the player hands it to Android up to a
 * length, and a longer queue stays inside the app.
 */
@UnstableApi
@Config(shadows = [RecordedMediaSession::class])
class PublishedQueueTest : PlayerBase() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var session: MediaSession
    private val controllers = mutableListOf<MediaController>()

    private val queues get() = RecordedMediaSession.queues

    @After fun releaseSession() {
        controllers.forEach(MediaController::release)
        if (::session.isInitialized) session.release()
        queues.clear()
        RecordedMediaSession.title = null
    }

    private fun openSession(version: Int = 29) {
        val published = PublishedQueue(h.player, PlaybackCommands.ofEveryController, version)
        h.player.addListener(published)
        session = MediaSession.Builder(context, h.player).setCallback(
            object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ) = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(PlaybackCommands.ofEveryController)
                    .setAvailablePlayerCommands(published.commandsOf(session, controller)).build()
            }
        ).build()
        published.session = session
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** A controller of the app, or the one of the notification, which stands for Android. */
    private fun connect(notification: Boolean): MediaController {
        val hints = Bundle().apply {
            if (notification) {
                putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true)
            }
        }
        val connecting =
            MediaController.Builder(context, session.token).setConnectionHints(hints).buildAsync()
        while (!connecting.isDone) idle()
        return connecting.get().also { controllers += it }
    }

    private fun songs(count: Int): List<Track> = List(count) { song(it % h.songs.tracks.size) }

    private fun tooLong(size: Int?) = size != null && size > 500

    @Test fun aQueueUpToTheLimitIsShownAndALongerOneIsNot() {
        openSession()
        val notification = connect(notification = true)
        val app = connect(notification = false)
        for (size in listOf(500, 501, 499, 5_000, 1)) {
            h.setQueue(songs(size))
            idle()
            val shown = size <= 500
            assertTrue("A queue over the limit was handed over: $queues", queues.none(::tooLong))
            assertEquals(
                "$size songs",
                shown,
                notification.isCommandAvailable(Player.COMMAND_GET_TIMELINE)
            )
            assertEquals("$size songs in the app", size, app.mediaItemCount)
            assertEquals("$size songs", if (shown) size else null, queues.last())
        }
    }

    @Test fun android11AndLaterShowAQueueOfEveryLength() {
        openSession(version = 30)
        connect(notification = true)
        h.setQueue(songs(5_000))
        idle()
        assertEquals(5_000, queues.last())
    }

    @Test fun aChangeOfTheLengthGivesBackNoOtherCommand() {
        openSession()
        val controllers = listOf(connect(notification = true), connect(notification = false))
        for (size in listOf(501, 3)) {
            h.setQueue(songs(size))
            idle()
            for (controller in controllers) {
                assertEquals(
                    "$size songs",
                    false,
                    controller.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)
                )
            }
        }
    }

    @Test fun aLongQueueLeavesTheOtherControls() {
        openSession()
        val notification = connect(notification = true)
        h.setQueue(songs(501), 3)
        h.settle()
        idle()
        for (command in listOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA
        )) {
            assertTrue("Command $command", notification.isCommandAvailable(command))
        }
        assertEquals(song(3).title, notification.mediaMetadata.title.toString())
        assertEquals(song(3).title, RecordedMediaSession.title)
        notification.seekToNext()
        idle()
        assertEquals(4, h.player.currentMediaItemIndex)
    }

    @Test fun aControllerThatConnectsDuringALongQueueDoesNotSeeIt() {
        openSession()
        h.setQueue(songs(501))
        idle()
        assertEquals(
            false,
            connect(notification = true).isCommandAvailable(Player.COMMAND_GET_TIMELINE)
        )
        assertNull(queues.last())
        assertEquals(501, connect(notification = false).mediaItemCount)
    }
}
