package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track

/** How far ahead of the song that plays the player reads at the most. */
private const val READS_AHEAD_MS = 90_000L

/** The most songs that are looked at, for songs that name no length. */
private const val MOST_AHEAD = 10

/**
 * Whether the player reads audio from the network now or soon: of the song that plays, or of one
 * behind it that it reaches within its reading ahead. [track] is what the queue knows of a song,
 * and [inPlaceOfAFile] tells of a song that is streamed although it names a file.
 */
@UnstableApi
fun Player.streamsSoon(
    track: (MediaItem) -> Track?,
    inPlaceOfAFile: (id: String) -> Boolean = { false }
): Boolean {
    var place = currentMediaItemIndex
    var ahead = 0L
    var looked = 0
    while (place != C.INDEX_UNSET && place < mediaItemCount && looked <= MOST_AHEAD) {
        val song = track(getMediaItemAt(place))
        // A file of the phone and a download have an address of their own.
        if (song?.localUri == null || inPlaceOfAFile(song.id)) return true
        if (looked > 0) ahead += song.durationMs
        if (ahead >= READS_AHEAD_MS) return false
        place = currentTimeline.getNextWindowIndex(place, repeatMode, false)
        looked++
    }
    return false
}
