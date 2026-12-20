package io.github.yyan115.opentune.playback

import android.os.Bundle
import androidx.media3.common.MediaItem

private const val RECORD = "track"

/**
 * The full record of a song as JSON text, which its queue item carries. It is in the request metadata, which stays inside the app. The extras of the
 * media metadata go to Android and to the apps that read the media controls, the whole queue at every change, so a queue of thousands of songs with
 * their records in the extras held up the screen.
 */
val MediaItem.songRecord: String? get() = requestMetadata.extras?.getString(RECORD)

fun MediaItem.Builder.setSongRecord(record: String): MediaItem.Builder = setRequestMetadata(
    MediaItem.RequestMetadata.Builder().setExtras(
        Bundle().apply {
            putString(RECORD, record)
        }
    ).build()
)
