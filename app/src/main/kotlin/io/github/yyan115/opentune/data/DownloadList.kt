package io.github.yyan115.opentune.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * A download of the queue. A [failed] one ended without a file and stays until it is cleared or
 * tried again. [error] is the code of its reason. A download that waits has one when the whole
 * queue stands still, and the reason is about every download.
 */
data class Download(val track: Track, val failed: Boolean = false, val error: String? = null)

/** The download that runs now and how far it came. */
data class DownloadTransfer(val trackId: String, val percent: Int)

/**
 * The stored queue of downloads: the ones that wait, in the order in which they were queued, and
 * the ones that failed. A download that is finished or cancelled leaves it. No call reads the whole
 * queue, so that a queue of thousands of songs costs as little memory as a short one.
 */
class DownloadList(private val library: LibraryStore) {
    private val revision = MutableStateFlow(0L)

    /** Changes with every change of the queue. */
    val changes = revision.asStateFlow()

    private fun changed() = revision.update { it + 1 }

    /**
     * Puts [downloads] at the end of the queue and returns how many it took. A song that waits
     * already keeps its place, and a song whose download failed waits again at the end.
     */
    fun add(downloads: List<Download>): Int = downloads.chunked(CHUNK).sumOf { chunk ->
        // A long list goes in by parts, so that the rest of the app can write in between.
        val taken = library.writableDatabase.inTransaction {
            var position = rawQuery("SELECT MAX(position) FROM download_queue", null).use {
                if (it.moveToFirst()) it.getLong(0) else 0L
            }
            chunk.count { download ->
                val id = download.track.id
                if (waits(this, id)) return@count false
                insertWithOnConflict(
                    "download_queue",
                    null,
                    ContentValues().apply {
                        put("track_id", id)
                        put("position", ++position)
                        put("payload", JsonCodec.storeTrack(download.track))
                        put("failed", if (download.failed) 1 else 0)
                        put("error", download.error)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE
                )
                true
            }
        }
        if (taken > 0) changed()
        taken
    }

    /**
     * The download whose turn is next, or null when none waits. The songs of [except] are left out.
     */
    fun next(except: Collection<String> = emptyList()): Download? =
        library.readableDatabase.rawQuery(
            "SELECT payload, failed, error FROM download_queue WHERE failed=0 " +
                "AND track_id NOT IN (${except.joinToString(",") { "?" }}) " +
                "ORDER BY position LIMIT 1",
            except.toTypedArray()
        ).use { if (it.moveToFirst()) read(it) else null }

    /**
     * The first download that TIDAL was not asked for since the queue stands still, or the [last]
     * one. Null when it was asked for all of them.
     */
    fun unasked(last: Boolean): Download? = library.readableDatabase.rawQuery(
        "SELECT payload, failed, error FROM download_queue WHERE failed=0 AND error IS NULL " +
            "ORDER BY position ${if (last) "DESC" else "ASC"} LIMIT 1",
        null
    ).use { if (it.moveToFirst()) read(it) else null }

    /** The download, without the ones of [except], that TIDAL was asked for longest ago. */
    fun askedLongestAgo(except: Collection<String>): Download? = library.readableDatabase.rawQuery(
        "SELECT payload, failed, error FROM download_queue WHERE failed=0 AND $NOTED " +
            "AND track_id NOT IN (${except.joinToString(",") { "?" }}) ORDER BY error LIMIT 1",
        except.toTypedArray()
    ).use { if (it.moveToFirst()) read(it) else null }

    /** How many downloads TIDAL was asked for since the queue stands still. */
    fun asked(): Int = library.readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM download_queue WHERE failed=0 AND error IS NOT NULL",
        null
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /**
     * Notes that TIDAL was asked for the song and did not give it. The note is stored, so that the
     * songs behind it have their turn also when Android ends the app between two tries. A song
     * that shows the reason keeps it.
     */
    fun noteAsked(trackId: String) = library.writableDatabase.inTransaction {
        val _ = update(
            "download_queue",
            ContentValues().apply { put("error", nextNote()) },
            "track_id=? AND failed=0 AND (error IS NULL OR $NOTED)",
            arrayOf(trackId)
        )
    }

    /** The notes are numbered, so that the songs have their turn again in the order of before. */
    private fun SQLiteDatabase.nextNote(): String {
        val last = rawQuery(
            "SELECT MAX(error) FROM download_queue WHERE failed=0 AND $NOTED",
            null
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        val number = last?.removePrefix(ASKED)?.toLongOrNull() ?: 0
        return ASKED + "${number + 1}".padStart(Long.MAX_VALUE.toString().length, '0')
    }

    /** The listener asks for these songs again, so they are songs that TIDAL was not asked for. */
    fun askAgain(trackIds: List<String>) = trackIds.chunked(CHUNK).forEach { ids ->
        val songs = "AND track_id IN (${ids.joinToString(",") { "?" }})"
        val _ = library.writableDatabase.clearReasons(songs, *ids.toTypedArray())
    }

    /** Whether the whole queue stands still, for the reason that one of its downloads has. */
    fun held(): Boolean = library.readableDatabase.rawQuery(
        "SELECT 1 FROM download_queue WHERE failed=0 AND error IS NOT NULL AND NOT $NOTED LIMIT 1",
        null
    ).use { it.moveToFirst() }

    /**
     * Keeps the reason with the code [error] for which the queue stands still. One download has it,
     * so that the reason shows once. The one that had it before stays noted as asked.
     */
    fun hold(trackId: String, error: String) {
        val changed = library.writableDatabase.inTransaction {
            val others = update(
                "download_queue",
                ContentValues().apply { put("error", nextNote()) },
                "failed=0 AND error IS NOT NULL AND NOT $NOTED AND track_id<>?",
                arrayOf(trackId)
            )
            val values = ContentValues().apply { put("error", error) }
            val same = "track_id=? AND failed=0 AND error IS NOT ?"
            others + update("download_queue", values, same, arrayOf(trackId, error))
        }
        if (changed > 0) changed()
    }

    /** The queue goes on. */
    fun release() {
        if (library.writableDatabase.clearReasons() > 0) changed()
    }

    private fun SQLiteDatabase.clearReasons(where: String = "", vararg values: String): Int =
        update(
            "download_queue",
            ContentValues().apply { putNull("error") },
            "failed=0 AND error IS NOT NULL $where",
            values
        )

    /** The downloads from place [offset] on, at most [limit] of them, in the order of the queue. */
    fun rows(offset: Int, limit: Int): List<Download> = library.readableDatabase.rawQuery(
        "SELECT payload, failed, error FROM download_queue ORDER BY position LIMIT ? OFFSET ?",
        arrayOf("$limit", "$offset")
    )
        .use { rows -> buildList { while (rows.moveToNext()) add(read(rows)) } }

    /** Whether the song with [trackId] waits for its download or is downloaded now. */
    fun waits(trackId: String): Boolean = waits(library.readableDatabase, trackId)

    private fun waits(db: SQLiteDatabase, trackId: String) = db.rawQuery(
        "SELECT 1 FROM download_queue WHERE track_id=? AND failed=0",
        arrayOf(trackId)
    ).use { it.moveToFirst() }

    /** How many downloads wait, with the one that runs, and how many failed. */
    fun waiting(): Int = count(failed = 0)
    fun failed(): Int = count(failed = 1)

    private fun count(failed: Int): Int = library.readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM download_queue WHERE failed=?",
        arrayOf("$failed")
    ).use {
        it.moveToFirst()
        it.getInt(0)
    }

    /**
     * Tells what watches the queue that it changed. A change that is part of a larger one tells it
     * again when the larger one is stored, see [Downloads.saveFinished].
     */
    internal fun announce() = changed()

    /** Takes a download out that waits or runs, and returns whether it was there. */
    @IgnorableReturnValue fun remove(trackId: String): Boolean = (
        library.writableDatabase.delete(
            "download_queue",
            "track_id=? AND failed=0",
            arrayOf(trackId)
        ) > 0
        ).also { if (it) changed() }

    /** Keeps the download as failed, for the reason with the code [error]. */
    fun fail(trackId: String, error: String) {
        library.writableDatabase.update(
            "download_queue",
            ContentValues().apply {
                put("failed", 1)
                put("error", error)
            },
            "track_id=?",
            arrayOf(trackId)
        )
        changed()
    }

    /** Takes every download out that waits or runs. The failed ones stay. */
    fun removeWaiting() {
        library.writableDatabase.delete("download_queue", "failed=0", null)
        changed()
    }

    fun removeFailed() {
        library.writableDatabase.delete("download_queue", "failed=1", null)
        changed()
    }

    private fun read(row: Cursor) = Download(
        JsonCodec.decodeTrack(JSONObject(row.getString(0))),
        row.getInt(1) == 1,
        row.getString(2)?.takeUnless { it.startsWith(ASKED) }
    )

    private inline fun <T> SQLiteDatabase.inTransaction(block: SQLiteDatabase.() -> T): T {
        beginTransaction()
        try {
            return block().also { setTransactionSuccessful() }
        } finally {
            endTransaction()
        }
    }

    private companion object {
        /**
         * The start of a note in the place of a reason: TIDAL was asked for the song while the
         * queue stands still. A number follows it.
         */
        const val ASKED = "asked:"
        const val NOTED = "error LIKE '$ASKED%'"
        const val CHUNK = 500
    }
}
