package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.MISSING_ID_PREFIX
import io.github.yyan115.opentune.core.SameFile
import io.github.yyan115.opentune.core.Track

/**
 * The song of the library for each song of the listener in a backup: the file that is on the phone,
 * or a song that waits for it. [songs] holds those of the backup by their id, and [played] a time
 * at which the backup says that each one played.
 */
@UnstableApi
class RestoredFiles(
    private val app: OpenTuneApp,
    private val songs: Map<String, Track>,
    private val played: Map<String, Long> = emptyMap()
) {
    private val facts = FileFacts(app)
    private val restored = HashMap<String, Track>()

    // The ids that songs of the backup have. Each of two copies of a file is for one of them.
    private val taken = HashSet<String>()

    // The number of each song among those of the backup that are told the same way.
    private val copies by lazy {
        songs.values.sortedBy(Track::id).groupBy { SameFile.missingId(it) }.values
            .flatMap { same -> same.mapIndexed { number, song -> song.id to number } }.toMap()
    }

    // The files of the phone, by their length in seconds, so that a song is compared with few.
    private val present by lazy {
        app.library.localTracks().filter(Track::isFile).groupBy { it.durationMs / SECOND_MS }
    }

    /** The song for the id of [songs], or null when the backup holds no song of that id. */
    fun find(id: String): Track? = songs[id]?.let(::of)

    /** The song for [song] of the backup. */
    fun of(song: Track): Track = restored.getOrPut(song.id) {
        val waiting = SameFile.missingId(song, copies[song.id] ?: 0)
        // The same file under the same id, then what an earlier restore added, then another file,
        // and then a copy that another song of the backup took, which is the only one there is.
        val found = kept(song)
            ?: app.library.get(waiting)
            ?: SameFile.pick(song, near(song).filter { it.id !in taken })
            ?: SameFile.pick(song, near(song))
            ?: song.copy(id = waiting, artwork = null)
        // A song that left the library left its plays under its id, which the backup still names.
        if (found.id != song.id && app.library.get(song.id) == null) {
            app.library.movePlays(song.id, found.id)
        }
        found.also { taken += it.id }
    }

    private fun kept(song: Track): Track? {
        val kept = app.library.get(song.id) ?: return null
        return kept.takeIf {
            song.id.startsWith(MISSING_ID_PREFIX) || SameFile.stillThere(song, facts.of(it)) ||
                replacedByACopy(song, facts.of(it))
        }
    }

    // The history of the phone holds a play that the backup has too, so the library is the one of
    // the backup, and the file in this place took the place of the one that played.
    private fun replacedByACopy(song: Track, file: Track): Boolean {
        val at = played[song.id] ?: return false
        return SameFile.copyInItsPlace(song, file) && app.library.hasPlay(song.id, at)
    }

    private fun near(song: Track): List<Track> {
        val second = song.durationMs / SECOND_MS
        return (second - 1..second + 1).flatMap { present[it].orEmpty() }.map(facts::of)
    }

    private companion object {
        const val SECOND_MS = 1_000L
    }
}
