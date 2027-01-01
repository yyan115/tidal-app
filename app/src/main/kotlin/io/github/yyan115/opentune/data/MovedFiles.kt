package io.github.yyan115.opentune.data

import android.database.sqlite.SQLiteDatabase
import io.github.yyan115.opentune.core.SameFile
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDeviceId

/**
 * The songs whose files are gone and that found them again. [renamed] names for each new file the
 * song that it became, [followed] every song that found its file, [pictures] the pictures that
 * those songs had, and [byHand] the addresses of files that the listener had added by hand, whose
 * access is of no use any more. [read] holds every song whose file is gone, as it was read for
 * the look for its file, so that none is read a second time when it leaves the library.
 */
class MovedFiles(
    val renamed: Map<String, String> = emptyMap(),
    val followed: Set<String> = emptySet(),
    val pictures: List<String?> = emptyList(),
    val byHand: List<String> = emptyList(),
    val read: Map<String, Track> = emptyMap()
)

/**
 * A file that was renamed or moved comes to a scan as a new file, and a file that was deleted can
 * have a copy that stays. Each song of [lost] whose file is among the [found] ones keeps its places
 * in playlists, its plays and its heart. [SameFile] tells which file is which, and when it cannot,
 * the song leaves the library with its file.
 *
 * Two sounds can have one name, size and length. A file is taken for a lost song only when their
 * tags tell that it holds the same sound, or when both changed last at the same time, as a file
 * and its renamed or copied self do.
 *
 * A file of [fresh], which the library did not hold before, becomes the file of the song, which
 * keeps its id, so that a queue that holds it goes on. A song that the library held before can be
 * in the queue itself, so it keeps its id and takes what the listener did with the lost one.
 *
 * It runs inside a change of the library.
 */
internal fun LibraryStore.followMovedFiles(
    lost: Set<String>,
    found: Set<String>,
    fresh: Map<String, Track>
): MovedFiles {
    val missing = lost.filter(::isDeviceId)
    if (missing.isEmpty()) return MovedFiles()
    // A song that an earlier version imported does not say how large its file is, and the record
    // of the scan does.
    val records = recordedFiles()
    fun sized(song: Track) =
        if (song.fileSize > 0) song else song.copy(fileSize = records[song.id]?.size ?: 0)
    fun isKnown(song: Track, file: Track) = SameFile.tagsTell(song, file) ||
        records[song.id]?.changed.let { it != null && it > 0 && it == records[file.id]?.changed }
    val read = songs(missing)
    val gone = read.map(::sized)
    val wanted = gone.mapTo(HashSet()) { it.fileSize }
    // Only the files that can have the size of a lost one are read, because a folder can hold
    // thousands of others. A new file that fits comes before a copy that was there.
    val possible = found.filter {
        isDeviceId(it) && records[it]?.size.let { size -> size == null || size in wanted }
    }
    val candidates = asStored(possible, fresh).map(::sized)
        .filter { it.fileSize > 0 && !it.isMissingFile }.sortedBy { it.id !in fresh }
        .groupByTo(HashMap()) { it.fileSize }
    // No file can be a lost one, as in most scans that find files gone.
    if (candidates.isEmpty()) return MovedFiles(read = read.associateBy(Track::id))
    val renamed = LinkedHashMap<String, Pair<Track, Track>>()
    val copies = LinkedHashMap<String, String>()
    // A song with a file of its name is served first, so that no other song takes that file.
    val named = gone.sortedBy { song ->
        candidates[song.fileSize].orEmpty().none { it.fileName == song.fileName }
    }
    for (song in named) {
        val fitting = candidates[song.fileSize] ?: continue
        val same = SameFile.pick(song, fitting.filter { isKnown(song, it) }) ?: continue
        if (same.id in fresh) {
            val _ = fitting.remove(same)
            renamed[same.id] = song to same
        } else {
            copies[song.id] = same.id
        }
    }
    val followed = renamed.values.mapTo(HashSet()) { it.first.id }.apply { addAll(copies.keys) }
    val direct = directTrackIds()
    val followers = gone.filter { it.id in followed }
    takeNewFiles(renamed.values)
    absorb(copies)
    // A picture that the song keeps with its new file needs no look for other songs that use it.
    val kept = renamed.values.filter { (old, new) -> old.artwork == new.artwork }
        .mapTo(HashSet()) { (old, _) -> old.id }
    return MovedFiles(
        renamed.mapValues { it.value.first.id },
        followed,
        followers.filterNot { it.id in kept }.map { it.artwork },
        followers.filter { it.id in direct }.mapNotNull { it.localUri },
        read.associateBy(Track::id)
    )
}

/**
 * Before the songs of [gone] leave the library with their folder, each one that the listener did
 * something with hands it to the same file among the songs that stay, such as one of the same
 * folder that was renamed and picked again. It runs inside a change of the library.
 */
internal fun LibraryStore.followToTheSongsThatStay(gone: Collection<String>): MovedFiles {
    val leaving = gone.filter(::isDeviceId).toHashSet()
    if (leaving.isEmpty()) return MovedFiles()
    val used = readableDatabase.rawQuery(
        "SELECT id FROM tracks WHERE favorite=1 OR played>0 " +
            "UNION SELECT track_id FROM playlist_tracks UNION SELECT track_id FROM plays",
        null
    ).use { rows ->
        buildSet { while (rows.moveToNext()) rows.getString(0).let { if (it in leaving) add(it) } }
    }
    if (used.isEmpty()) return MovedFiles()
    return followMovedFiles(used, deviceSongIds() - leaving, fresh = emptyMap())
}

/**
 * The songs of [ids] that the library holds. Those of [fresh] were stored from the objects that are
 * at hand, so only the others are read. One that left the library during the scan is none.
 */
private fun LibraryStore.asStored(ids: List<String>, fresh: Map<String, Track>): List<Track> {
    val (atHand, others) = ids.partition { it in fresh }
    if (atHand.isEmpty()) return songs(others)
    val held = deviceSongIds()
    return atHand.filter { it in held }.map(fresh::getValue) + songs(others)
}

/** Gives the song of each first one of [pairs] the file of the second one, which goes. */
private fun LibraryStore.takeNewFiles(pairs: Collection<Pair<Track, Track>>) {
    if (pairs.isEmpty()) return
    val db = writableDatabase
    db.paired(pairs.associate { (old, new) -> new.id to old.id }) {
        db.execSQL("DELETE FROM local_sources WHERE track_id IN (SELECT kept FROM pairs)")
        db.movePairedFiles()
        db.handOver()
    }
    rewrite(pairs.map { (old, new) -> new.copy(id = old.id, addedAt = old.addedAt) })
}

/** Gives the files of each song of the keys of [into] to the song that is named for it. */
internal fun LibraryStore.moveFiles(into: Map<String, String>) {
    val db = writableDatabase
    db.paired(into) { db.movePairedFiles() }
}

private fun SQLiteDatabase.movePairedFiles() {
    execSQL("UPDATE local_sources SET track_id=$KEPT WHERE track_id IN $GONE")
    execSQL("UPDATE OR IGNORE folder_tracks SET track_id=$KEPT WHERE track_id IN $GONE")
}

/**
 * Gives what the listener did with each song of the keys of [into] to the song that is named for
 * it: its places in playlists, its plays and its heart. The songs of the keys leave the library
 * with the records of their files. Each table is changed once for all of them, because most of
 * them hold no index on the song. It runs inside a change of the library.
 */
internal fun LibraryStore.absorb(into: Map<String, String>) {
    if (into.isEmpty()) return
    val db = writableDatabase
    db.paired(into) { db.handOver() }
}

// Does what [absorb] does for the songs of the table pairs.
private fun SQLiteDatabase.handOver() {
    execSQL("UPDATE OR IGNORE playlist_tracks SET track_id=$KEPT WHERE track_id IN $GONE")
    execSQL("UPDATE OR IGNORE repeat_releases SET track_id=$KEPT WHERE track_id IN $GONE")
    execSQL("UPDATE plays SET track_id=$KEPT WHERE track_id IN $GONE")
    // Only a song whose other one was saved or played changes.
    execSQL(
        "UPDATE tracks SET favorite=MAX(favorite,${ofTheGone("favorite")}), " +
            "played=MAX(played,${ofTheGone("played")}) WHERE id IN " +
            "(SELECT p.kept $OF_PAIRS WHERE o.favorite=1 OR o.played>0)"
    )
    for (table in listOf("playlist_tracks", "repeat_releases", "local_sources")) {
        execSQL("DELETE FROM $table WHERE track_id IN $GONE")
    }
    execSQL("DELETE FROM folder_tracks WHERE track_id IN $GONE")
    execSQL("DELETE FROM tracks WHERE id IN $GONE")
}

private const val GONE = "(SELECT gone FROM pairs)"
private const val KEPT = "(SELECT kept FROM pairs WHERE gone=track_id)"

// CROSS JOIN makes SQLite go through the pairs and look up each song, not the other way round.
private const val OF_PAIRS = "FROM pairs p CROSS JOIN tracks o ON o.id=p.gone"

private fun ofTheGone(column: String) =
    "IFNULL((SELECT MAX(o.$column) $OF_PAIRS WHERE p.kept=tracks.id),0)"

// Runs [change] while the table pairs holds the pairs of [into]. A table of temporary rows is seen
// by the connection of the change alone.
private fun SQLiteDatabase.paired(into: Map<String, String>, change: () -> Unit) {
    execSQL("CREATE TEMP TABLE pairs (gone TEXT PRIMARY KEY, kept TEXT NOT NULL)")
    execSQL("CREATE INDEX temp.pairs_kept ON pairs(kept)")
    compileStatement("INSERT INTO pairs VALUES (?,?)").use { insert ->
        for ((gone, kept) in into) {
            insert.bindString(1, gone)
            insert.bindString(2, kept)
            val _ = insert.executeInsert()
        }
    }
    change()
    execSQL("DROP TABLE pairs")
}

/** What the records of a song say about its file: its size and the time of its last change. */
private class RecordedFile(val size: Long, val changed: Long)

private fun LibraryStore.recordedFiles(): Map<String, RecordedFile> = readableDatabase.rawQuery(
    "SELECT track_id, MAX(size), MAX(modified) FROM local_sources GROUP BY track_id",
    null
).use { rows ->
    buildMap {
        while (rows.moveToNext()) {
            put(rows.getString(0), RecordedFile(rows.getLong(1), rows.getLong(2)))
        }
    }
}

/** Whether the song of [id] belongs to a file that is recorded under another key than [key]. */
internal fun LibraryStore.holdsAnotherFile(id: String, key: String): Boolean =
    readableDatabase.rawQuery(
        "SELECT 1 FROM local_sources WHERE track_id=? AND key<>?",
        arrayOf(id, key)
    ).use { it.moveToFirst() }
