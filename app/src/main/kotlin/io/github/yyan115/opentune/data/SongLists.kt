package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import org.json.JSONException

/** The stored song lists that stay while newer ones come, see [pruneLeavingSongLists]. */
private const val KEPT_SONG_LISTS = 300

/** The older lists are all judged again after this long, see [pruneOldSongLists]. */
private const val JUDGED_AGAIN_MS = 7L * 24 * 60 * 60 * 1000

/** The note of the last time that they were judged. */
private const val JUDGED = "song-lists-judged"

/**
 * The stored song lists of albums, playlists and mixes, the newest first. A list that is stored
 * again gets the highest number, so the numbers of the rows give the order, and the lists
 * themselves are not read for it.
 */
private const val OLD_LISTS =
    "SELECT account, kind FROM cloud_cache WHERE kind LIKE 'release:%' ORDER BY +rowid DESC"

/**
 * Removes the lists that have just left the newest ones, unless they have a song on the phone,
 * which offline mode shows. Nothing else reads an older list, and TIDAL sends it again when its
 * page opens. A new list takes the time of one older list, however many there are.
 */
fun LibraryStore.pruneLeavingSongLists() = synchronized(songListsStored) {
    // Every list that was stored moved at most one older list past the newest ones. Lists that
    // are stored while this runs are judged by the run that waits behind this one.
    val left = songListsStored.getAndSet(0)
    if (left > 0) {
        val _ = pruneSongLists("$OLD_LISTS LIMIT $left OFFSET $KEPT_SONG_LISTS")
    }
}

/**
 * Does what [pruneLeavingSongLists] does for every older list, such as those that an earlier
 * version stored, or whose downloads were removed. For the start of the app, off the main thread.
 * Thousands of songs take seconds to read, so it does this once a week.
 */
fun LibraryStore.pruneOldSongLists() {
    if (cacheAge(SHARED, JUDGED) < JUDGED_AGAIN_MS) return
    if (pruneSongLists("$OLD_LISTS LIMIT -1 OFFSET $KEPT_SONG_LISTS")) cache(SHARED, JUDGED, "")
}

/** Whether there was any list to judge. */
private fun LibraryStore.pruneSongLists(query: String): Boolean {
    val old = synchronized(this) {
        readableDatabase.rawQuery(query, null).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1)) }
        }
    }
    // One list at a time, with a pause, so that the library stays free for the screens.
    for ((account, kind) in old) {
        synchronized(this) { removeWithoutSongsOfThePhone(account, kind) }
        Thread.sleep(1)
    }
    return old.isNotEmpty()
}

private fun LibraryStore.removeWithoutSongsOfThePhone(account: String, kind: String) {
    val songs = try {
        cache(account, kind)?.let(JsonCodec::decodeTracks)
    } catch (error: JSONException) {
        //noinspection SilentCatch: a list that cannot be read is of no use, and it goes
        null
    }
    if (songs == null || songs(songs.map(Track::id)).none(Track::onDevice)) {
        val _ = writableDatabase.delete(
            "cloud_cache",
            "account=? AND kind=?",
            arrayOf(account, kind)
        )
    }
}
