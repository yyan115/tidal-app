package io.github.yyan115.opentune.playback

import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import org.json.JSONObject

/**
 * The tracks of the queue that the player reports. Each item holds the record of its song as a
 * text. A text is read once, however often the player reports, so that a queue of thousands of
 * songs is not read again at every change of it.
 */
@UnstableApi
class QueueTracks(private val log: DebugLog) {
    private val byRecord = HashMap<String, Track>()

    // A song of the player that cannot be read is written down once, not at every report.
    private val unreadable = HashSet<String>()

    /** Takes the tracks of [queue] before the player reports it, so that no text of it is read. */
    fun know(queue: NewQueue) = byRecord.putAll(queue.tracks)

    /** The tracks of [queue] in their order. A song that cannot be read is left out. */
    fun of(queue: Timeline): List<Track> {
        val records = queue.items().mapNotNull { it.songRecord }
        val tracks = records.mapNotNull { byRecord[it] ?: read(it) }
        // More tracks than the queue has songs means that some of them left the queue.
        if (byRecord.size > records.size) byRecord.keys.retainAll(records.toSet())
        return tracks
    }

    private fun read(record: String): Track? {
        if (record in unreadable) return null
        val track = log.readOrNull(Fault.QUEUE_UNREADABLE, "song of the player") {
            JsonCodec.decodeTrack(JSONObject(record))
        }
        if (track == null) unreadable += record else byRecord[record] = track
        return track
    }
}
