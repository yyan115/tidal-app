package io.github.yyan115.opentune.core

/**
 * The music that TIDAL marks as AI-generated, and the choice of the listener to allow it. TIDAL
 * marks tracks and albums. Artists, playlists, mixes and videos carry no mark. A marked item always
 * shows its tag. While the listener does not allow AI content, a marked track does not play and a
 * marked album does not open: a list shows them greyed out, and no queue takes such a track.
 */
object AiContent {
    fun blocked(track: Track, allowed: Boolean): Boolean = !allowed && track.ai

    fun blocked(release: Release, allowed: Boolean): Boolean = !allowed && release.ai

    /** The tracks of [list] that may play, in their order. */
    fun playable(list: List<Track>, allowed: Boolean): List<Track> =
        if (allowed) list else list.filterNot(Track::ai)

    /**
     * Where a queue of the playable tracks of [list] starts when the track at [index] was chosen. A
     * track that may not play gives its place to the next one that may. The result is a position in
     * [playable]. It is null when no track from [index] on may play.
     */
    fun startIndex(list: List<Track>, index: Int, allowed: Boolean): Int? {
        if (list.isEmpty()) return null
        val chosen = index.coerceIn(list.indices)
        if (allowed) return chosen
        val first = (chosen..list.lastIndex).firstOrNull { !list[it].ai } ?: return null
        return (0 until first).count { !list[it].ai }
    }
}
