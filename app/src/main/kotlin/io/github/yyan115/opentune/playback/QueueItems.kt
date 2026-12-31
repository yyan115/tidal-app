package io.github.yyan115.opentune.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.mayLoadPicture
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The item of the queue for [track], without its stream address. [manual] marks a track that the
 * listener added by hand, so that it plays ahead of the rest of the queue. [place] is its
 * [placeInList]. [similar] marks a track that Autoplay added.
 */
fun trackMetadata(
    track: Track,
    manual: Boolean = false,
    place: Int? = null,
    similar: Boolean = false
): MediaItem.Builder = MediaItem.Builder().setMediaId(track.id)
    .setSongRecord(
        JsonCodec.storeTrack(track),
        place
    ).setMediaMetadata(
        MediaMetadata.Builder().setTitle(
            track.title
        ).setArtist(track.artist).setAlbumTitle(track.album)
            .setArtworkUri(
                // A car or a headset loads this address itself.
                track.artwork?.takeIf(::mayLoadPicture)?.let(Uri::parse)
            ).setIsBrowsable(false).setIsPlayable(true)
            .setExtras(
                android.os.Bundle().apply {
                    if (manual) putBoolean(MANUAL_EXTRA, true)
                    if (similar) putBoolean(SIMILAR_EXTRA, true)
                    if (track.ai) putBoolean(AI_EXTRA, true)
                }.takeUnless { it.isEmpty }
            ).build()
    )

/** The item of the queue that the screen sets: the stream address is found when it plays. */
fun unresolvedItem(
    track: Track,
    manual: Boolean = false,
    place: Int? = null,
    similar: Boolean = false
): MediaItem = trackMetadata(
    track,
    manual,
    place,
    similar
).setUri("opentune://track/${Uri.encode(track.id)}").build()

/** The [items] of a new queue, and the track of each item by the text of its [songRecord]. */
class NewQueue(val items: List<MediaItem>, val tracks: Map<String, Track>)

/**
 * The queue of [tracks] for the player. It has their order, or the [order] of places in them that
 * [orderOfPlay] gave, and each item then keeps the place that its song has in [tracks]. Each item
 * holds the full record of its song as a text, so the items of thousands of songs take [worker] a
 * while, and the main thread does not wait.
 */
suspend fun newQueue(
    tracks: List<Track>,
    order: List<Int>? = null,
    worker: CoroutineDispatcher = Dispatchers.Default
): NewQueue = withContext(worker) {
    val byRecord = HashMap<String, Track>(tracks.size * 2)
    val items = (order ?: tracks.indices).map { place ->
        val track = tracks[place]
        unresolvedItem(track, place = place.takeIf { order != null })
            .also { item -> item.songRecord?.let { byRecord[it] = track } }
    }
    NewQueue(items, byRecord)
}
