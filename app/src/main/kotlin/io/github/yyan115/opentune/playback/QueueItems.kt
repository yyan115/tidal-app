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
 * listener added by hand, so that it plays ahead of the rest of the queue.
 */
fun trackMetadata(track: Track, manual: Boolean = false): MediaItem.Builder =
    MediaItem.Builder().setMediaId(track.id)
        .setSongRecord(
            JsonCodec.storeTrack(track)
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
                        if (track.ai) putBoolean(AI_EXTRA, true)
                    }.takeUnless { it.isEmpty }
                ).build()
        )

/** The item of the queue that the screen sets: the stream address is found when it plays. */
fun unresolvedItem(track: Track, manual: Boolean = false): MediaItem =
    trackMetadata(track, manual).setUri("opentune://track/${Uri.encode(track.id)}").build()

/** The [items] of a new queue, and the track of each item by the text of its [songRecord]. */
class NewQueue(val items: List<MediaItem>, val tracks: Map<String, Track>)

/**
 * The queue of [tracks] for the player. The track at [first] goes ahead of the others, which keep
 * their order, and null leaves every track in its place. Each item holds the full record of its
 * song as a text, so the items of thousands of songs take [worker] a while, and the main thread
 * does not wait.
 */
suspend fun newQueue(
    tracks: List<Track>,
    first: Int? = null,
    worker: CoroutineDispatcher = Dispatchers.Default
): NewQueue = withContext(worker) {
    val ordered = if (first == null) {
        tracks
    } else {
        listOf(tracks[first]) + tracks.filterIndexed { place, _ -> place != first }
    }
    val byRecord = HashMap<String, Track>(ordered.size * 2)
    val items = ordered.map { track ->
        unresolvedItem(track).also { item -> item.songRecord?.let { byRecord[it] = track } }
    }
    NewQueue(items, byRecord)
}
