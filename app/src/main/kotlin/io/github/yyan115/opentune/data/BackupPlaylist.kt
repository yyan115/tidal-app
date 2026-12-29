package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track

/** A playlist as a backup holds it. [own] holds the songs of the listener by their place. */
@UnstableApi
class BackupPlaylist(val title: String, val tracks: List<Track>, val own: List<Place>) {
    /** The song of the listener with the id [song] that stands at [at] in the whole list. */
    class Place(val at: Int, val song: String)

    /** The whole list, with the song of the library that [files] has for each of the listener. */
    fun songs(files: RestoredFiles): List<Track> {
        val others = tracks.map { if (it.isFile) files.of(it) else it }.iterator()
        val merged = ArrayList<Track>(tracks.size + own.size)
        for (place in own.sortedBy { it.at }) {
            while (merged.size < place.at && others.hasNext()) merged += others.next()
            files.find(place.song)?.let { merged += it }
        }
        others.forEach { merged += it }
        return merged.distinctBy(Track::id)
    }
}

/** A play of a song of the listener, as a backup holds it. */
class OwnPlay(val song: String, val playedAt: Long, val listenedMs: Long)
