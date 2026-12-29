package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.MISSING_ID_PREFIX
import io.github.yyan115.opentune.core.SameFile
import io.github.yyan115.opentune.core.Track

/**
 * The song of the library for each song of the listener in a backup: the file that is on the phone,
 * or a song that waits for it. [songs] holds those of the backup by their id.
 */
@UnstableApi
class RestoredFiles(private val app: OpenTuneApp, private val songs: Map<String, Track>) {
    private val facts = FileFacts(app)
    private val restored = HashMap<String, Track>()

    // The ids that songs of the backup have. Each of two copies of a file is for one of them.
    private val taken = HashSet<String>()

    // The files of the phone, by their length in seconds, so that a song is compared with few.
    private val present by lazy {
        app.library.localTracks().filter(Track::isFile).groupBy { it.durationMs / SECOND_MS }
    }

    /** The song for the id of [songs], or null when the backup holds no song of that id. */
    fun find(id: String): Track? = songs[id]?.let(::of)

    /** The song for [song] of the backup. */
    fun of(song: Track): Track = restored.getOrPut(song.id) {
        val waiting = SameFile.missingId(song)
        // The same file under the same id, then what an earlier restore added, then another file.
        val found = kept(song)
            ?: app.library.get(waiting)
            ?: SameFile.pick(song, near(song).filter { it.id !in taken })
            ?: song.copy(id = waiting, artwork = null)
        found.also { taken += it.id }
    }

    private fun kept(song: Track): Track? {
        val kept = app.library.get(song.id) ?: return null
        return kept.takeIf {
            song.id.startsWith(MISSING_ID_PREFIX) || SameFile.stillThere(song, facts.of(it))
        }
    }

    private fun near(song: Track): List<Track> {
        val second = song.durationMs / SECOND_MS
        return (second - 1..second + 1).flatMap { present[it].orEmpty() }.map(facts::of)
    }

    private companion object {
        const val SECOND_MS = 1_000L
    }
}
