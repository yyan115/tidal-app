package io.github.yyan115.opentune.core

/**
 * Leaves out of a list of songs the ones that played within the window of the Avoid repeats
 * setting, and writes a line that says how many songs were left. Radio, mixes and the music that
 * follows the queue take their songs through this.
 */
class FreshSongs(
    /** The window of the setting in minutes. Zero turns the setting off. */
    private val minutes: () -> Int,
    /** The ids of the songs that played since a time in milliseconds. */
    private val playedSince: suspend (sinceMs: Long) -> Set<String>,
    private val log: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis
) {
    /** The songs of [tracks] that did not play lately. [source] names the list in the line. */
    suspend fun of(tracks: List<Track>, source: String): List<Track> {
        val window = minutes()
        val recent = if (window <= 0) emptySet() else playedSince(now() - window * 60_000L)
        val kept = RepeatPolicy.dropRecent(tracks, Track::id, recent)
        log(
            "$source: ${kept.size} songs" + if (kept.size < tracks.size) {
                ", ${tracks.size - kept.size} played lately left out"
            } else {
                ""
            }
        )
        return kept
    }
}
