package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.LocalPlaylist

/**
 * Which playlist of the phone each playlist of a backup goes into. A playlist of the phone takes
 * one playlist of the backup at most, so two of one name stay two. [before] holds the playlists of
 * the phone as they were before the restore, and [names] how often the backup has each name.
 *
 * A name that the backup has once names one playlist, and it goes into the one of that name. A name
 * that it has several times names none of them, so a playlist of the backup goes into one of that
 * name only when the two share a song, or the one on the phone is empty.
 */
class PlaylistPlaces(private val before: List<LocalPlaylist>, private val names: Map<String, Int>) {
    private val taken = HashSet<String>()

    /** The playlist for the one of the backup with [title] and [songs], or null for a new one. */
    fun take(title: String, songs: Set<String>): LocalPlaylist? {
        val free = before.filter { it.title == title && it.id !in taken }
        val fitting = if (names[title] == 1) {
            free
        } else {
            free.filter { playlist ->
                playlist.trackIds.isEmpty() || playlist.trackIds.any(songs::contains)
            }
        }
        // The one with the same songs is the same list. Else the one that shares the most.
        return fitting.maxWithOrNull(
            compareBy<LocalPlaylist> { it.trackIds.toSet() == songs }
                .thenBy { playlist -> playlist.trackIds.count(songs::contains) }
                .thenByDescending { it.trackIds.size }
        )?.also { taken += it.id }
    }
}
