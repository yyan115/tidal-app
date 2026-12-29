package io.github.yyan115.opentune.data

import android.database.sqlite.SQLiteDatabase
import io.github.yyan115.opentune.core.MISSING_ID_PREFIX
import io.github.yyan115.opentune.core.Track

// The first text after every id of a missing song.
private const val MISSING_ID_END = "local:missing;"

/**
 * The ids of the songs of a restored backup that wait for a file, by the size of that file. A scan
 * of a folder asks for them for each new file, so they are read from the library once: reading
 * them anew each time takes longer with every song that waits. The library calls this under its
 * lock, and it tells of each song that it stores. An id stays here after its song has its file, so
 * the caller looks at each song again.
 */
internal class WaitingSongs(private val database: () -> SQLiteDatabase) {
    private var bySize: HashMap<Long, MutableSet<String>>? = null

    /** The ids of the songs that waited for a file of [size] bytes. */
    fun of(size: Long): Set<String> = (bySize ?: read().also { bySize = it })[size].orEmpty()

    /** Takes note of [song], which the library stores now. */
    fun stored(song: Track) {
        if (song.isMissingFile && song.id.startsWith(MISSING_ID_PREFIX)) {
            bySize?.getOrPut(song.fileSize) { LinkedHashSet() }?.add(song.id)
        }
    }

    // The database finds the size in the text of each song, which costs far less than reading
    // every song.
    private fun read() = HashMap<Long, MutableSet<String>>().also { found ->
        val field = "\"fileSize\":"
        val size = "CAST(SUBSTR(payload, INSTR(payload, ?) + ${field.length}, 20) AS INTEGER)"
        database().rawQuery(
            "SELECT id, $size FROM tracks WHERE id>=? AND id<? AND INSTR(payload, ?)>0",
            arrayOf(field, MISSING_ID_PREFIX, MISSING_ID_END, field)
        ).use { rows ->
            while (rows.moveToNext()) {
                found.getOrPut(rows.getLong(1)) { LinkedHashSet() }.add(rows.getString(0))
            }
        }
    }
}
