package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.isDeviceId

/**
 * Whether the song with the id [id] plays without the account of TIDAL: a file of the device, or a
 * download that is among [onDevice].
 */
fun staysWithoutAccount(id: String, onDevice: Set<String>) = isDeviceId(id) || id in onDevice

/**
 * Takes the songs out of the queue that need the account of TIDAL: every song that is no file of
 * the device and not among the downloads, [onDevice]. The songs that stay keep their order. When
 * the song that plays goes, playback pauses, because nobody asked for the song after it. Returns
 * how many songs left.
 */
@UnstableApi
fun Player.removeSongsOfAccount(onDevice: Set<String>): Int {
    fun MediaItem.stays() = staysWithoutAccount(mediaId, onDevice)
    val before = mediaItemCount
    if (currentMediaItem?.stays() == false) pause()
    val place = removeBesideCurrent { _, item -> !item.stays() }
    removeLeftCurrent(place) { !it.stays() }
    return before - mediaItemCount
}
