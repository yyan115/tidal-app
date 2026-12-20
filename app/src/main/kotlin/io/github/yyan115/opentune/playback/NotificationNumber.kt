package io.github.yyan115.opentune.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider

/**
 * The number of the player notification, which is how Android tells one notification from another.
 * The media controls of Android 13 and 14 can handle the removal of a notification seconds late. A
 * new notification with the same number was then taken for the removed one, and Android dismissed
 * it and stopped the song. So a notification that comes after the one before it was removed has
 * another number.
 */
@UnstableApi
class NotificationNumber {
    @Volatile var current = FIRST
        private set

    /** The notification is removed, and the next one gets another number. */
    fun next() {
        current = if (current == LAST) FIRST else current + 1
    }

    companion object {
        const val FIRST = DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID

        /**
         * Enough numbers that one comes back long after its notification is gone. The downloads
         * have a number outside the range.
         */
        const val LAST = FIRST + 99
    }
}
