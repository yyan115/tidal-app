package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import io.github.yyan115.opentune.core.isDeviceId

/**
 * Takes the songs out of the queue that need the account of TIDAL: every song that is no file of
 * the device and not among the downloads, [onDevice]. The songs that stay keep their order. When
 * the song that plays goes, playback pauses, because nobody asked for the song after it. Returns
 * how many songs left.
 */
fun Player.removeSongsOfAccount(onDevice: Set<String>): Int {
    fun MediaItem.stays() = isDeviceId(mediaId) || mediaId in onDevice
    val before = mediaItemCount
    if (currentMediaItem?.stays() == false) pause()
    var end = mediaItemCount
    while (end > 0) {
        if (getMediaItemAt(end - 1).stays()) {
            end--
            continue
        }
        // The songs that go are mostly in one piece, which leaves in one step.
        var start = end - 1
        while (start > 0 && !getMediaItemAt(start - 1).stays()) start--
        removeMediaItems(start, end)
        // A listener of the player can change the queue during the step.
        end = minOf(start, mediaItemCount)
    }
    return before - mediaItemCount
}
