package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Track

/** The songs that are stored in one change, after which a screen that waits gets the library. */
private const val SONGS_OF_A_STEP = 100

/**
 * Puts [tracks] at the end of the playlist that [playlist] gives, which may make it: all of them
 * or none. Thousands of songs take seconds to store. They are stored first, in steps that leave
 * the library free in between, and their places in one short change at the end.
 */
fun LibraryStore.addAllToPlaylist(
    tracks: List<Track>,
    playlist: () -> LocalPlaylist
): LocalPlaylist {
    for (step in tracks.chunked(SONGS_OF_A_STEP)) {
        atomically { step.forEach(::saveCopy) }
        // Without the pause this thread can take the library again before one that waits for it.
        Thread.sleep(1)
    }
    return atomically {
        val list = playlist()
        addPlaces(list.id, tracks)
        list
    }
}

/** The places of the songs of [tracks] that the library holds, behind those that are there. */
private fun LibraryStore.addPlaces(playlistId: String, tracks: List<Track>) {
    val db = writableDatabase
    var position = db.rawQuery(
        "SELECT COALESCE(MAX(position),-1)+1 FROM playlist_tracks WHERE playlist_id=?",
        arrayOf(playlistId)
    ).use {
        it.moveToFirst()
        it.getLong(0)
    }
    val held = db.compileStatement("SELECT COUNT(*) FROM tracks WHERE id=?")
    val insert = db.compileStatement(
        "INSERT OR IGNORE INTO playlist_tracks(playlist_id,track_id,position) VALUES (?,?,?)"
    )
    held.use {
        insert.use {
            for (track in tracks) {
                // A file that left the library stays out of the playlist.
                if (track.isFile) {
                    held.bindString(1, track.id)
                    if (held.simpleQueryForLong() == 0L) continue
                }
                insert.bindString(1, playlistId)
                insert.bindString(2, track.id)
                insert.bindLong(3, position)
                if (insert.executeInsert() != -1L) position++
            }
        }
    }
}
