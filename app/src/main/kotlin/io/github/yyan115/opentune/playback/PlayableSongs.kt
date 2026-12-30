package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession

/**
 * The answer to a request that replaces the queue, with only the items that are songs. A song of
 * the app has an address or carries its record. A request that the app could not turn into a song
 * has neither. The start moves back by the items that are left out before it.
 *
 * A request without a single song fails, and the queue then stays as it is. Media3 takes an empty
 * answer as a new queue, which would empty the one that plays.
 */
@UnstableApi
fun playableSongs(
    asked: MediaSession.MediaItemsWithStartPosition
): MediaSession.MediaItemsWithStartPosition {
    val songs = playableSongs(asked.mediaItems)
    var start = asked.startIndex
    if (start != C.INDEX_UNSET) {
        start = asked.mediaItems.take(start).count(MediaItem::isSong).coerceAtMost(songs.lastIndex)
    }
    return MediaSession.MediaItemsWithStartPosition(songs, start, asked.startPositionMs)
}

/** The items of [asked] that are songs, see [playableSongs]. */
fun playableSongs(asked: List<MediaItem>): List<MediaItem> {
    val songs = asked.filter(MediaItem::isSong)
    if (songs.isEmpty()) throw NoSuchElementException("no song for the request")
    return songs
}

private fun MediaItem.isSong() = localConfiguration != null || songRecord != null
