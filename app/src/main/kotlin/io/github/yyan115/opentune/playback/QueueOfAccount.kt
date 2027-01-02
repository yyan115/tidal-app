package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.isDeviceId

/**
 * Whether the song with the id [id] plays without the account of TIDAL: a file of the device, or a
 * download that is among [onDevice].
 */
fun staysWithoutAccount(id: String, onDevice: Set<String>) = isDeviceId(id) || id in onDevice

/**
 * Takes the title, the artist and the cover off the song that plays when no song of the queue stays
 * without the account, and says whether it did. [onDevice] names the downloads. Android keeps for
 * its quick settings what the notification of a player said last, and no app can take that back, so
 * the notification says nothing of a song before it goes.
 */
@UnstableApi
fun Player.loseTheNameBeforeLeaving(onDevice: Set<String>): Boolean {
    val current = currentMediaItem ?: return false
    val songs = 0 until mediaItemCount
    if (songs.any { staysWithoutAccount(getMediaItemAt(it).mediaId, onDevice) }) return false
    pause()
    // A stopped player loads nothing for the item that takes the place of the song.
    stop()
    // A screen reader hears "null" for a missing title or artist, and nothing for an empty one.
    val none = MediaMetadata.Builder().setTitle("").setArtist("").build()
    val nameless = current.buildUpon().setMediaMetadata(none).build()
    replaceMediaItem(currentMediaItemIndex, nameless)
    return true
}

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
