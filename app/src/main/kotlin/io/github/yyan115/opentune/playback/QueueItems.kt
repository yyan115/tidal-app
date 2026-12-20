package io.github.yyan115.opentune.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track

/**
 * The item of the queue for [track], without its stream address. [manual] marks a track that the
 * listener added by hand, so that it plays ahead of the rest of the queue.
 */
fun trackMetadata(track: Track, manual: Boolean = false): MediaItem.Builder =
    MediaItem.Builder().setMediaId(track.id)
        .setSongRecord(
            JsonCodec.encodeTrack(track).toString()
        ).setMediaMetadata(
            MediaMetadata.Builder().setTitle(
                track.title
            ).setArtist(track.artist).setAlbumTitle(track.album)
                .setArtworkUri(
                    track.artwork?.let(Uri::parse)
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
