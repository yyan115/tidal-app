package io.github.yyan115.opentune.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import org.json.JSONObject

private const val RECORD = "track"
private const val PLACE = "place"

/**
 * The full record of a song as JSON text, which its queue item carries. It is in the request
 * metadata, which stays inside the app. The extras of the media metadata go to Android and to the
 * apps that read the media controls, the whole queue at every change, so a queue of thousands of
 * songs with their records in the extras held up the screen.
 */
val MediaItem.songRecord: String? get() = requestMetadata.extras?.getString(RECORD)

/**
 * The place that the song of this item has in its list. Only the items of a list that the screen
 * sends in the order of shuffle carry one, see [orderOfPlay].
 */
val MediaItem.placeInList: Int?
    get() = requestMetadata.extras?.takeIf { it.containsKey(PLACE) }?.getInt(PLACE)

@IgnorableReturnValue
fun MediaItem.Builder.setSongRecord(record: String, place: Int? = null): MediaItem.Builder =
    setRequestMetadata(
        MediaItem.RequestMetadata.Builder().setExtras(
            Bundle().apply {
                putString(RECORD, record)
                if (place != null) putInt(PLACE, place)
            }
        ).build()
    )

/**
 * The track of the record of this item. A record that cannot be read gives null and a line in the
 * log.
 */
fun MediaItem.readTrack(log: DebugLog): Track? = songRecord?.let {
    log.readOrNull(Fault.QUEUE_UNREADABLE, "song of the player") {
        JsonCodec.decodeTrack(JSONObject(it))
    }
}
