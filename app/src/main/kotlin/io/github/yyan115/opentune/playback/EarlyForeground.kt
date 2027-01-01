package io.github.yyan115.opentune.playback

import android.app.Notification
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.R as SessionR

/**
 * Moves the playback service to the foreground before the player plays (see [SessionPlayer]). The
 * notification has the number and the channel of the player notification of Media3, which takes its
 * place as soon as it is ready and decides from then on when the service leaves the foreground.
 */
@UnstableApi
class EarlyForeground(
    private val service: MediaSessionService,
    private val notifications: DefaultMediaNotificationProvider,
    private val number: () -> Int
) {
    /** Shows the song that is about to play. A service in the foreground stays as it is. */
    fun enter(session: MediaSession, song: MediaMetadata) {
        if (inForeground()) return
        show(
            builder().setContentTitle(song.title).setContentText(song.artist)
                .setContentIntent(session.sessionActivity)
                .setStyle(MediaStyleNotificationHelper.MediaStyle(session)).build()
        )
    }

    /**
     * Ends a service that has nothing to play. The button of a headset and the widget start the
     * service with the promise that it moves to the foreground, and Android ends an app that breaks
     * the promise. So the service moves there and leaves at once, also when it seems to be there
     * already: Android 10 to 13 keep the type of the foreground of a service that has left it.
     */
    fun endWithoutPlaying() {
        show(builder().build())
        ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
        service.stopSelf()
    }

    /**
     * Android 14 and later give a service the type zero while it is not in the foreground. Earlier
     * versions keep the last type there, and this then says true for a service that left. Media3
     * moves such a service to the foreground itself when a song starts.
     */
    private fun inForeground() = service.foregroundServiceType != 0

    private fun builder(): NotificationCompat.Builder {
        val channel = notifications.notificationChannelInfo
        NotificationManagerCompat.from(service).createNotificationChannel(
            NotificationChannelCompat.Builder(
                channel.id,
                NotificationManagerCompat.IMPORTANCE_LOW
            ).setName(channel.name).build()
        )
        // Android 12 and later wait a moment before they show it, and the notification of Media3
        // is there by then.
        return NotificationCompat.Builder(service, channel.id)
            .setSmallIcon(SessionR.drawable.media3_notification_small_icon)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
    }

    private fun show(notification: Notification) {
        try {
            ServiceCompat.startForeground(
                service,
                number(),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } catch (refused: IllegalStateException) {
            //noinspection SilentCatch: the player writes that it paused when Android refuses the sound
            // Android 12 and later refuse it to an app in the background that nobody pressed play
            // for. The player then plays when Android lets it, as Media3 handles the same refusal.
            android.util.Log.w(
                "OpenTune",
                "Android keeps the player out of the foreground",
                refused
            )
        }
    }
}
