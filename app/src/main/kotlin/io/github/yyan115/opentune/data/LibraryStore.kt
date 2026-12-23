package io.github.yyan115.opentune.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import io.github.yyan115.opentune.core.DEVICE_ID_PREFIX
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDeviceId
import io.github.yyan115.opentune.core.wellFormed
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The signs of a stored answer that are read in one go. A sign takes up to four bytes, and Android
 * reads two megabytes at most.
 */
private const val CACHE_PART = 400_000

/** The rows of the stored answers that belong to no account. */
private const val SHARED = "shared"
private const val LISTENER = "listener"
private const val LEAVING = "leaving"

/**
 * The songs of TIDAL that no mark, no file and no playlist of the device names. It takes the start
 * of the numbers of files, [DEVICE_ID_PREFIX].
 */
private const val NAMED_BY_NOTHING = "favorite=0 AND payload NOT LIKE '%\"localUri\"%' " +
    "AND substr(id, 1, ${DEVICE_ID_PREFIX.length})<>? " +
    "AND id NOT IN (SELECT track_id FROM playlist_tracks) " +
    "AND id NOT IN (SELECT track_id FROM download_files)"

/**
 * The plays that a backup reads or writes in one step. The library is locked during a step, so a
 * step has to be short for the screen to stay free, and long enough for the work of a long history
 * not to be slow.
 */
const val PLAY_PAGE = 500

/**
 * The version of the library database. A new version needs a database file of its release in
 * app/src/androidTest/assets/upgrade, see scripts/upgrade_database.sh.
 */
const val LIBRARY_VERSION = 8

class LibraryStore(context: Context, databaseName: String = "library.db") :
    SQLiteOpenHelper(context, databaseName, null, LIBRARY_VERSION) {
    private val appContext = context.applicationContext
    private val artworkDirectory = File(context.applicationContext.filesDir, "artwork")
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE tracks (id TEXT PRIMARY KEY, payload TEXT NOT NULL, favorite INTEGER NOT NULL DEFAULT 0, played INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE TABLE playlists (id TEXT PRIMARY KEY, title TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE playlist_tracks (playlist_id TEXT NOT NULL, track_id TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(playlist_id,track_id), FOREIGN KEY(playlist_id) REFERENCES playlists(id) ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX recent_tracks ON tracks(played DESC)")
        createCollectionTables(db)
        createHistoryTables(db)
        createFolderTables(db)
        createSourceTables(db)
        createRepeatTables(db)
        createDownloadFileTables(db)
        createDownloadQueueTables(db)
        // A new library knows that nobody signed in yet. The library of an earlier version does
        // not know who did, see listener.
        db.insert(
            "cloud_cache",
            null,
            ContentValues().apply {
                put("account", SHARED)
                put("kind", LISTENER)
                put("payload", NOBODY)
            }
        )
    }
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
        // What is removed is written over, so that nothing of an account stays in the file.
        db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createCollectionTables(db)
        if (oldVersion < 3) {
            // Version 1 databases just received the new cache table above, which already has the
            // column.
            if (oldVersion == 2) {
                db.execSQL("ALTER TABLE cloud_cache ADD COLUMN updated INTEGER NOT NULL DEFAULT 0")
            }
            createHistoryTables(db)
        }
        if (oldVersion < 4) createFolderTables(db)
        if (oldVersion < 5) {
            createSourceTables(db)
            // Files that exist already were found by a scan or added by hand. The next scan reads
            // them again, because their version is zero.
            db.rawQuery(
                "SELECT id, payload FROM tracks WHERE id LIKE 'local:%'",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val track =
                        runCatching { JsonCodec.decodeTrack(JSONObject(cursor.getString(1))) }
                            .onFailure {
                                appContext.logFault(
                                    Fault.LIBRARY_UNREADABLE,
                                    "file song in an upgrade",
                                    it
                                )
                            }.getOrNull()
                            ?: continue
                    val uri = track.localUri ?: continue
                    val inFolder = db.rawQuery(
                        "SELECT 1 FROM folder_tracks WHERE track_id=?",
                        arrayOf(track.id)
                    ).use { it.moveToFirst() }
                    db.insertWithOnConflict(
                        "local_sources",
                        null,
                        ContentValues().apply {
                            put("key", DocumentKey.of(uri))
                            put("track_id", track.id)
                            put("direct", if (inFolder) 0 else 1)
                        },
                        SQLiteDatabase.CONFLICT_IGNORE
                    )
                }
            }
        }
        if (oldVersion < 6) createRepeatTables(db)
        if (oldVersion < 7) createDownloadFileTables(db)
        if (oldVersion < 8) createDownloadQueueTables(db)
    }

    // A file on the device is known by the document it came from. [version] says how it was read,
    // [direct] says that the listener added it by hand.

    /**
     * The audio files that downloads became, by the key of the file. A folder scan leaves these
     * files out, because their tracks are known.
     */
    private fun createDownloadFileTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE download_files (key TEXT PRIMARY KEY, track_id TEXT NOT NULL)")
    }

    /**
     * The queue of downloads, see [DownloadList]. The indexes hold what is asked for at every
     * change, so that it costs the same however long the queue is.
     */
    private fun createDownloadQueueTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE download_queue (track_id TEXT PRIMARY KEY, position INTEGER NOT NULL, payload TEXT NOT NULL, failed INTEGER NOT NULL DEFAULT 0, error TEXT)"
        )
        db.execSQL("CREATE UNIQUE INDEX download_queue_position ON download_queue(position)")
        db.execSQL("CREATE INDEX download_queue_failed ON download_queue(failed, position)")
    }

    @Synchronized fun recordDownloadFile(key: String, trackId: String) {
        writableDatabase.insertWithOnConflict(
            "download_files",
            null,
            ContentValues().apply {
                put("key", key)
                put("track_id", trackId)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized fun isDownloadFile(key: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM download_files WHERE key=?", arrayOf(key)).use {
            it.moveToFirst()
        }

    /** The track that a download of the file became, or null when the file is not a download. */
    @Synchronized fun downloadTrackIdFor(key: String): String? = readableDatabase.rawQuery(
        "SELECT track_id FROM download_files WHERE key=?",
        arrayOf(key)
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    /**
     * Joins a track of a file with the download that the file became. Version 0.8.1 and earlier
     * listed such a file twice, once as a download and once as a file that was added by hand or
     * found in a folder. The place of the file in playlists passes to the download, and the file
     * track goes. Returns how many it joined.
     */
    @Synchronized fun mergeFilesIntoDownloads(): Int {
        val pairs = readableDatabase.rawQuery(
            "SELECT s.track_id, d.track_id FROM local_sources s JOIN download_files d ON d.key=s.key WHERE s.track_id<>d.track_id",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
            }
        }
        for ((file, download) in pairs) {
            if (get(download) == null) continue
            val cover = get(file)?.artwork
            writableDatabase.execSQL(
                "UPDATE OR IGNORE playlist_tracks SET track_id=? WHERE track_id=?",
                arrayOf(download, file)
            )
            removeLocalTrack(file)
            removeCoverIfUnused(cover)
        }
        return pairs.size
    }

    @Synchronized fun removeDownloadFile(trackId: String) {
        writableDatabase.delete("download_files", "track_id=?", arrayOf(trackId))
    }

    /**
     * A track that the listener allowed again stays out of the avoid-repeats window until it plays
     * once more.
     */
    private fun createRepeatTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE repeat_releases (track_id TEXT PRIMARY KEY, released_at INTEGER NOT NULL)"
        )
    }

    private fun createSourceTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE local_sources (key TEXT PRIMARY KEY, track_id TEXT NOT NULL, modified INTEGER NOT NULL DEFAULT 0, size INTEGER NOT NULL DEFAULT 0, version INTEGER NOT NULL DEFAULT 0, direct INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX local_sources_track ON local_sources(track_id)")
    }

    private fun createFolderTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE local_folders (id TEXT PRIMARY KEY, uri TEXT NOT NULL UNIQUE, name TEXT NOT NULL, scanned_at INTEGER NOT NULL DEFAULT 0, track_count INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE folder_tracks (folder_id TEXT NOT NULL, track_id TEXT NOT NULL, PRIMARY KEY(folder_id, track_id), FOREIGN KEY(folder_id) REFERENCES local_folders(id) ON DELETE CASCADE)"
        )
    }

    private fun createHistoryTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE plays (id INTEGER PRIMARY KEY AUTOINCREMENT, track_id TEXT NOT NULL, played_at INTEGER NOT NULL, listened_ms INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX plays_time ON plays(played_at DESC)")
        db.execSQL(
            "CREATE TABLE pending_scrobbles (id INTEGER PRIMARY KEY AUTOINCREMENT, listened_at INTEGER NOT NULL, payload TEXT NOT NULL)"
        )
    }

    private fun createCollectionTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE cloud_cache (account TEXT NOT NULL, kind TEXT NOT NULL, payload TEXT NOT NULL, updated INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(account,kind))"
        )
        db.execSQL(
            "CREATE TABLE pending_favorites (account TEXT NOT NULL, track_id TEXT NOT NULL, favorite INTEGER NOT NULL, PRIMARY KEY(account,track_id))"
        )
    }

    /**
     * The stored answer of the account, or null. Android stops an app that reads a row of more than
     * two megabytes in one go, and the list of some thousand saved tracks is longer than that, so a
     * long answer is read by parts.
     */
    @Synchronized fun cache(account: String, kind: String): String? {
        fun <T> row(column: String, read: (Cursor) -> T): T? = readableDatabase.rawQuery(
            "SELECT $column FROM cloud_cache WHERE account=? AND kind=?",
            arrayOf(account, kind)
        )
            .use { if (it.moveToFirst()) read(it) else null }
        val length = row("LENGTH(payload)") { it.getInt(0) } ?: return null
        return buildString(length) {
            for (from in 1..length step CACHE_PART) {
                append(row("SUBSTR(payload,$from,$CACHE_PART)") { it.getString(0) } ?: return null)
            }
        }
    }

    @Synchronized fun cache(account: String, kind: String, payload: String) {
        if (account.isBlank()) return
        writableDatabase.insertWithOnConflict(
            "cloud_cache",
            null,
            ContentValues().apply {
                put("account", account)
                put("kind", kind)
                put("payload", payload.wellFormed())
                put("updated", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    /**
     * Keeps only the [keep] most recently written cache entries whose kind starts with [prefix].
     */
    @Synchronized fun pruneCache(prefix: String, keep: Int) {
        writableDatabase.execSQL(
            "DELETE FROM cloud_cache WHERE kind LIKE ? AND rowid NOT IN (SELECT rowid FROM cloud_cache WHERE kind LIKE ? ORDER BY updated DESC LIMIT ?)",
            arrayOf<Any>("$prefix%", "$prefix%", keep)
        )
    }

    @Synchronized fun cacheAge(account: String, kind: String): Long = readableDatabase.rawQuery(
        "SELECT updated FROM cloud_cache WHERE account=? AND kind=?",
        arrayOf(account, kind)
    ).use {
        if (it.moveToFirst()) {
            System.currentTimeMillis() - it.getLong(0)
        } else {
            Long.MAX_VALUE
        }
    }

    @Synchronized fun clearCache(account: String) {
        writableDatabase.delete("cloud_cache", "account=?", arrayOf(account))
    }

    /**
     * Removes the answers of TIDAL that are kept for [account]. The songs of [saved], which are on
     * the device, stay marked as saved, and no other song of TIDAL does. A song that no file, no
     * play and no playlist of the device names leaves the library, with its lyrics. All of it
     * happens, or nothing.
     */
    @Synchronized fun forgetAccount(account: String, saved: List<Track>) = atomically {
        saved.forEach { setFavorite(it, true) }
        clearFavorites(favorites().filterNot(Track::onDevice).map(Track::id))
        clearCache(account)
        writableDatabase.execSQL(
            "DELETE FROM repeat_releases WHERE track_id NOT IN (SELECT track_id FROM plays)"
        )
        writableDatabase.execSQL(
            "DELETE FROM tracks WHERE played=0 AND id NOT IN (SELECT track_id FROM plays) " +
                "AND $NAMED_BY_NOTHING",
            arrayOf(DEVICE_ID_PREFIX)
        )
        removeLyricsWithoutSong()
    }

    private fun removeLyricsWithoutSong() = writableDatabase.execSQL(
        "DELETE FROM cloud_cache WHERE account=? AND kind LIKE 'lyrics:%' " +
            "AND substr(kind, 8) NOT IN (SELECT id FROM tracks)",
        arrayOf(SHARED)
    )

    /** The addresses of the covers of all songs of the library. */
    @Synchronized fun covers(): Set<String> =
        readableDatabase.rawQuery("SELECT payload FROM tracks", null).use { rows ->
            buildSet { while (rows.moveToNext()) track(rows)?.artwork?.let(::add) }
        }

    /**
     * The account that signed in last, [NOBODY] before the first one, or null when it is not known,
     * as in the library of an earlier version. It outlives a sign-out.
     */
    @Synchronized fun listener(): String? = cache(SHARED, LISTENER)

    /** The account whose sign-out began and did not come to its end, or null. */
    @Synchronized fun leaving(): String? = cache(SHARED, LEAVING)

    /** Keeps that the sign-out of [account] began, until [left]. */
    @Synchronized fun leave(account: String) = cache(SHARED, LEAVING, account)

    /** The sign-out came to its end. */
    @Synchronized fun left() {
        writableDatabase.delete("cloud_cache", "account=? AND kind=?", arrayOf(SHARED, LEAVING))
        emptyTheChanges()
    }

    /**
     * Moves the latest changes into the file of the database and empties the file that held them,
     * because that one still has every row that was removed.
     */
    private fun emptyTheChanges() = writableDatabase
        .rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }

    /**
     * Keeps [account] as the one that signed in last. When another one did before, or somebody
     * who is not known, its listens for ListenBrainz go, no song of TIDAL is marked as saved any
     * more, and no stored answer for another account stays. All of it happens, or nothing.
     * [same] says that the library is the one of [account], although it does not know it yet.
     */
    @Synchronized fun changeListener(account: String, same: Boolean = false) {
        atomically {
            if (!same && listener().let { it != NOBODY && it != account }) {
                clearFavorites(favorites().filterNot(Track::isFile).map(Track::id))
                writableDatabase.delete("pending_scrobbles", null, null)
                writableDatabase.delete(
                    "cloud_cache",
                    "account NOT IN (?, ?)",
                    arrayOf(SHARED, account)
                )
            }
            cache(SHARED, LISTENER, account)
        }
        emptyTheChanges()
    }

    @Synchronized fun queueFavorite(account: String, trackId: String, favorite: Boolean) {
        if (account.isBlank()) return
        writableDatabase.insertWithOnConflict(
            "pending_favorites",
            null,
            ContentValues().apply {
                put("account", account)
                put("track_id", trackId)
                put("favorite", if (favorite) 1 else 0)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun pendingFavorites(account: String): Map<String, Boolean> = readableDatabase.rawQuery(
        "SELECT track_id,favorite FROM pending_favorites WHERE account=?",
        arrayOf(account)
    ).use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1) == 1) }
    }

    @Synchronized fun favoriteSynced(account: String, trackId: String, favorite: Boolean) {
        writableDatabase.delete(
            "pending_favorites",
            "account=? AND track_id=? AND favorite=?",
            arrayOf(account, trackId, if (favorite) "1" else "0")
        )
    }

    @Synchronized fun save(track: Track) {
        val previous = get(track.id)
        val merged = if (previous?.localUri != null && track.localUri == null) {
            track.copy(localUri = previous.localUri, quality = previous.quality)
        } else {
            track
        }
        val values = ContentValues().apply {
            put("id", track.id)
            put("payload", JsonCodec.storeTrack(merged))
        }
        // A track that is new is inserted with its values, and the update then changes nothing.
        // Both steps are stored together, so that a stop between them keeps no half of a song.
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict("tracks", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            db.update("tracks", values, "id=?", arrayOf(track.id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        revision.value++
    }

    /**
     * Saves [track] with the file that a download became and records the file under [key], in one
     * step: both are stored, or neither.
     */
    @Synchronized fun saveDownload(track: Track, key: String) = atomically {
        save(track)
        recordDownloadFile(key, track.id)
    }

    /**
     * Stores many tracks in one step, keeping the copies that are already stored. Used for browse
     * lists.
     */
    @Synchronized fun saveAll(tracks: List<Track>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            tracks.forEach { track ->
                db.insertWithOnConflict(
                    "tracks",
                    null,
                    ContentValues().apply {
                        put("id", track.id)
                        put("payload", JsonCodec.storeTrack(track))
                    },
                    SQLiteDatabase.CONFLICT_IGNORE
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private val unreadable = HashSet<String>()

    /**
     * The song of an entry, or null when the entry cannot be read. It is written once, and the rest
     * of the library stays in use.
     */
    private fun track(row: Cursor): Track? {
        val text = row.getString(0)
        return try {
            JsonCodec.decodeTrack(JSONObject(text))
        } catch (error: org.json.JSONException) {
            //noinspection SilentCatch: the library is read often, and an entry that cannot be read is written the first time
            if (unreadable.add(text)) {
                appContext.logFault(Fault.LIBRARY_UNREADABLE, "stored song", error)
            }
            null
        }
    }

    @Synchronized fun get(id: String): Track? =
        readableDatabase.rawQuery("SELECT payload FROM tracks WHERE id=?", arrayOf(id)).use {
            if (it.moveToFirst()) track(it) else null
        }

    @Synchronized fun localTracks(): List<Track> = queryTracks(
        "SELECT payload FROM tracks WHERE payload LIKE '%\"localUri\"%' ORDER BY rowid DESC"
    ).filter(Track::onDevice).sortedByDescending(Track::addedAt)

    @Synchronized fun favorites(): List<Track> =
        queryTracks("SELECT payload FROM tracks WHERE favorite=1 ORDER BY rowid DESC")

    @Synchronized fun recent(): List<Track> =
        queryTracks("SELECT payload FROM tracks WHERE played>0 ORDER BY played DESC LIMIT 30")

    @Synchronized fun isFavorite(id: String): Boolean =
        readableDatabase.rawQuery("SELECT favorite FROM tracks WHERE id=?", arrayOf(id)).use {
            it.moveToFirst() && it.getInt(0) == 1
        }

    @Synchronized fun setFavorite(track: Track, favorite: Boolean) {
        save(track)
        writableDatabase.update(
            "tracks",
            ContentValues().apply { put("favorite", if (favorite) 1 else 0) },
            "id=?",
            arrayOf(track.id)
        )
        revision.value++
    }

    /** Marks the tracks as not saved. The tracks stay in the library. */
    @Synchronized fun clearFavorites(ids: Collection<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            ids.forEach {
                db.update(
                    "tracks",
                    ContentValues().apply { put("favorite", 0) },
                    "id=?",
                    arrayOf(it)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        revision.value++
    }

    @Synchronized fun played(track: Track) {
        save(track)
        writableDatabase.update(
            "tracks",
            ContentValues().apply { put("played", System.currentTimeMillis()) },
            "id=?",
            arrayOf(track.id)
        )
        revision.value++
    }

    /**
     * Records that a track was listened to for [listenedMs]. These rows feed the local listening
     * statistics.
     */
    @Synchronized
    fun recordPlay(track: Track, listenedMs: Long, at: Long = System.currentTimeMillis()) {
        save(track)
        writableDatabase.insert(
            "plays",
            null,
            ContentValues().apply {
                put("track_id", track.id)
                put("played_at", at)
                put("listened_ms", listenedMs)
            }
        )
    }

    data class PlayCount(val track: Track, val plays: Int, val listenedMs: Long)

    @Synchronized
    fun topTracks(since: Long, limit: Int = 25): List<PlayCount> = readableDatabase.rawQuery(
        "SELECT t.payload, COUNT(*) c, SUM(p.listened_ms) FROM plays p " +
            "JOIN tracks t ON t.id=p.track_id " +
            "WHERE p.played_at>=? GROUP BY p.track_id ORDER BY c DESC, SUM(p.listened_ms) DESC LIMIT ?",
        arrayOf(since.toString(), limit.toString())
    ).use {
        buildList {
            while (it.moveToNext()) {
                track(it)?.let { track -> add(PlayCount(track, it.getInt(1), it.getLong(2))) }
            }
        }
    }

    @Synchronized fun listeningTotals(since: Long): Pair<Int, Long> = readableDatabase.rawQuery(
        "SELECT COUNT(*), COALESCE(SUM(listened_ms),0) FROM plays WHERE played_at>=?",
        arrayOf(since.toString())
    ).use {
        it.moveToFirst()
        it.getInt(0) to
            it.getLong(1)
    }

    data class PlayEntry(val track: Track, val playedAt: Long, val listenedMs: Long)

    /**
     * A page of the history. [last] is the row of the last play that the page covers, which is
     * where the next page starts, also when [plays] leaves out a row whose song cannot be read.
     * An empty page is the end of the history.
     */
    class PlayPage(val plays: List<PlayEntry>, val last: Long, val rows: Int)

    /**
     * Up to [limit] plays that are stored after the row [after], oldest row first. A long history
     * is read page by page, so that it is never in memory whole and the library is free to others
     * between the pages.
     */
    @Synchronized fun playsAfter(after: Long, limit: Int): PlayPage = readableDatabase.rawQuery(
        "SELECT t.payload, p.played_at, p.listened_ms, p.id FROM plays p " +
            "JOIN tracks t ON t.id=p.track_id WHERE p.id>? ORDER BY p.id LIMIT ?",
        arrayOf(after.toString(), limit.toString())
    ).use {
        var last = after
        var rows = 0
        val plays = buildList {
            while (it.moveToNext()) {
                rows++
                last = it.getLong(3)
                track(it)?.let { track -> add(PlayEntry(track, it.getLong(1), it.getLong(2))) }
            }
        }
        PlayPage(plays, last, rows)
    }

    /** Every play, for the callers that hold few of them. A backup reads [playsAfter] instead. */
    fun exportPlays(): List<PlayEntry> = buildList {
        var page = playsAfter(0, PLAY_PAGE)
        while (page.rows > 0) {
            addAll(page.plays)
            page = playsAfter(page.last, PLAY_PAGE)
        }
    }

    /**
     * Adds history entries that are not stored yet and returns how many were new. The entries are
     * stored in one step, so a caller with a long history passes it in parts of a few hundred.
     */
    @Synchronized fun importPlays(entries: List<PlayEntry>): Int {
        val db = writableDatabase
        var added = 0
        val saved = mutableSetOf<String>()
        db.beginTransaction()
        try {
            for (entry in entries) {
                val known = db.rawQuery(
                    "SELECT 1 FROM plays WHERE track_id=? AND played_at=?",
                    arrayOf(entry.track.id, entry.playedAt.toString())
                ).use { it.moveToFirst() }
                if (!known) {
                    // A song with many plays is stored once for each part.
                    if (saved.add(entry.track.id)) save(entry.track)
                    db.insert(
                        "plays",
                        null,
                        ContentValues().apply {
                            put("track_id", entry.track.id)
                            put("played_at", entry.playedAt)
                            put("listened_ms", entry.listenedMs)
                        }
                    )
                    added++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return added
    }

    @Synchronized fun moveInPlaylist(playlistId: String, from: Int, to: Int) {
        val ids = readableDatabase.rawQuery(
            "SELECT track_id FROM playlist_tracks WHERE playlist_id=? ORDER BY position",
            arrayOf(playlistId)
        ).use { buildList { while (it.moveToNext()) add(it.getString(0)) } }.toMutableList()
        if (from !in ids.indices || to !in ids.indices || from == to) return
        ids.add(to, ids.removeAt(from))
        val db = writableDatabase
        db.beginTransaction()
        try {
            ids.forEachIndexed { position, id ->
                db.update(
                    "playlist_tracks",
                    ContentValues().apply { put("position", position) },
                    "playlist_id=? AND track_id=?",
                    arrayOf(playlistId, id)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        revision.value++
    }

    /**
     * The ids of the tracks that played since [sinceMs], in epoch milliseconds, without the tracks
     * that the listener allowed again after their last play. These are the tracks that the
     * avoid-repeats window excludes.
     */
    @Synchronized fun playedSince(sinceMs: Long): Set<String> = excludedSince(
        sinceMs
    ).map { it.first }.toSet()

    /**
     * The tracks that the avoid-repeats window excludes, each with the time of its last play, the
     * latest play first.
     */
    @Synchronized
    fun excludedSince(sinceMs: Long): List<Pair<String, Long>> = readableDatabase.rawQuery(
        "SELECT p.track_id, MAX(p.played_at) FROM plays p " +
            "LEFT JOIN repeat_releases r ON r.track_id=p.track_id " +
            "WHERE p.played_at>=? AND (r.released_at IS NULL OR p.played_at>r.released_at) " +
            "GROUP BY p.track_id ORDER BY MAX(p.played_at) DESC",
        arrayOf(sinceMs.toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(cursor.getString(0) to cursor.getLong(1))
            }
        }
    }

    /** Lets a track play again at once. Its next play starts the window anew. */
    @Synchronized fun allowAgain(trackId: String, at: Long = System.currentTimeMillis()) {
        writableDatabase.insertWithOnConflict(
            "repeat_releases",
            null,
            ContentValues().apply {
                put("track_id", trackId)
                put("released_at", at)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
        revision.value++
    }

    /**
     * Runs [writes] as one change: all of it is stored, or none of it. What watches the library
     * reads again at the end, because a read during the change sees the library as it was before.
     */
    @Synchronized fun <T> atomically(writes: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        val result = try {
            writes().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
        revision.value++
        return result
    }

    /**
     * Clears the plays. A song of TIDAL that only its plays named leaves the library with them,
     * and so do its lyrics.
     */
    @Synchronized fun clearHistory() {
        atomically {
            writableDatabase.execSQL(
                "DELETE FROM tracks WHERE (played>0 OR id IN (SELECT track_id FROM plays)) " +
                    "AND $NAMED_BY_NOTHING",
                arrayOf(DEVICE_ID_PREFIX)
            )
            removeLyricsWithoutSong()
            writableDatabase.delete("plays", null, null)
            writableDatabase.delete("repeat_releases", null, null)
            writableDatabase.update(
                "tracks",
                ContentValues().apply { put("played", 0) },
                null,
                null
            )
        }
        revision.value++
    }

    @Synchronized fun queueScrobble(listenedAt: Long, payload: String) {
        writableDatabase.insert(
            "pending_scrobbles",
            null,
            ContentValues().apply {
                put("listened_at", listenedAt)
                put("payload", payload.wellFormed())
            }
        )
    }

    @Synchronized
    fun pendingScrobbles(limit: Int = 50): List<Pair<Long, String>> = readableDatabase.rawQuery(
        "SELECT id,payload FROM pending_scrobbles ORDER BY id LIMIT ?",
        arrayOf(limit.toString())
    ).use {
        buildList {
            while (it.moveToNext()) {
                add(it.getLong(0) to it.getString(1))
            }
        }
    }

    @Synchronized fun scrobblesSent(ids: List<Long>) {
        ids.forEach { writableDatabase.delete("pending_scrobbles", "id=?", arrayOf(it.toString())) }
    }

    /**
     * Deletes a picture of the artwork folder when no track uses it. A track may point at a picture
     * outside that folder, and that picture stays.
     */
    private fun removeCoverIfUnused(address: String?) {
        val file = address?.let { Uri.parse(it).path }?.let(::File) ?: return
        if (file.parentFile != artworkDirectory) return
        val used = readableDatabase.rawQuery(
            "SELECT 1 FROM tracks WHERE payload LIKE ? LIMIT 1",
            arrayOf("%" + file.name + "%")
        ).use { it.moveToFirst() }
        if (!used) file.delete()
    }

    @Synchronized fun removeLocal(id: String) {
        val cover = get(id)?.artwork
        removeLocalTrack(id)
        removeCoverIfUnused(cover)
    }

    private fun removeLocalTrack(id: String) {
        if (isDeviceId(id)) {
            writableDatabase.beginTransaction()
            try {
                writableDatabase.delete("playlist_tracks", "track_id=?", arrayOf(id))
                writableDatabase.delete("local_sources", "track_id=?", arrayOf(id))
                writableDatabase.delete("folder_tracks", "track_id=?", arrayOf(id))
                writableDatabase.delete("tracks", "id=?", arrayOf(id))
                writableDatabase.setTransactionSuccessful()
            } finally {
                writableDatabase.endTransaction()
            }
        } else {
            // The song loses its file and the record of the file together.
            atomically {
                get(id)?.let { track ->
                    writableDatabase.update(
                        "tracks",
                        ContentValues().apply {
                            put(
                                "payload",
                                JsonCodec.storeTrack(track.copy(localUri = null, quality = null))
                            )
                        },
                        "id=?",
                        arrayOf(id)
                    )
                }
                writableDatabase.delete("download_files", "track_id=?", arrayOf(id))
            }
        }
        revision.value++
    }

    @Synchronized fun createPlaylist(title: String): LocalPlaylist {
        val trimmed = title.trim().wellFormed()
        require(trimmed.isNotEmpty())
        val id = "local:${UUID.randomUUID()}"
        writableDatabase.insertOrThrow(
            "playlists",
            null,
            ContentValues().apply {
                put("id", id)
                put("title", trimmed)
            }
        )
        revision.value++
        return LocalPlaylist(id, trimmed)
    }

    @Synchronized fun playlists(): List<LocalPlaylist> = readableDatabase.rawQuery(
        "SELECT id,title FROM playlists ORDER BY title COLLATE NOCASE",
        null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val ids = readableDatabase.rawQuery(
                    "SELECT track_id FROM playlist_tracks WHERE playlist_id=? ORDER BY position",
                    arrayOf(id)
                ).use { buildList { while (it.moveToNext()) add(it.getString(0)) } }
                val cover = ids.asSequence().take(12).mapNotNull { get(it)?.artwork }.firstOrNull()
                add(LocalPlaylist(id, cursor.getString(1), ids, cover))
            }
        }
    }

    @Synchronized fun addToPlaylist(playlistId: String, track: Track) {
        save(track)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val position = db.rawQuery(
                "SELECT COALESCE(MAX(position),-1)+1 FROM playlist_tracks WHERE playlist_id=?",
                arrayOf(playlistId)
            ).use {
                it.moveToFirst()
                it.getInt(0)
            }
            db.insertWithOnConflict(
                "playlist_tracks",
                null,
                ContentValues().apply {
                    put("playlist_id", playlistId)
                    put("track_id", track.id)
                    put("position", position)
                },
                SQLiteDatabase.CONFLICT_IGNORE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        revision.value++
    }

    @Synchronized fun playlistTracks(id: String): List<Track> = readableDatabase.rawQuery(
        "SELECT t.payload FROM tracks t JOIN playlist_tracks p ON t.id=p.track_id WHERE p.playlist_id=? ORDER BY p.position",
        arrayOf(id)
    ).use { buildList { while (it.moveToNext()) track(it)?.let(::add) } }

    @Synchronized fun deletePlaylist(id: String) {
        writableDatabase.delete("playlists", "id=?", arrayOf(id))
        revision.value++
    }

    @Synchronized fun renamePlaylist(id: String, title: String) {
        require(title.isNotBlank())
        writableDatabase.update(
            "playlists",
            ContentValues().apply { put("title", title.trim().wellFormed()) },
            "id=?",
            arrayOf(id)
        )
        revision.value++
    }

    @Synchronized fun removeFromPlaylist(id: String, trackId: String) {
        writableDatabase.delete(
            "playlist_tracks",
            "playlist_id=? AND track_id=?",
            arrayOf(id, trackId)
        )
        revision.value++
    }

    @Synchronized private fun queryTracks(sql: String): List<Track> = readableDatabase.rawQuery(
        sql,
        null
    ).use { buildList { while (it.moveToNext()) track(it)?.let(::add) } }

    // Folders on the device that the listener chose, and the tracks that a scan found in each.

    @Synchronized fun folders(): List<LocalFolder> = readableDatabase.rawQuery(
        "SELECT id, uri, name, scanned_at, track_count FROM local_folders ORDER BY name COLLATE NOCASE",
        null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    LocalFolder(
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getString(2),
                        cursor.getLong(3),
                        cursor.getInt(4)
                    )
                )
            }
        }
    }

    /** Adds a folder, or returns the one that exists for the same address. */
    @Synchronized fun addFolder(uri: String, name: String): LocalFolder {
        val id = java.security.MessageDigest.getInstance(
            "SHA-256"
        ).digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
        writableDatabase.insertWithOnConflict(
            "local_folders",
            null,
            ContentValues().apply {
                put("id", id)
                put("uri", uri)
                put("name", name)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
        revision.value++
        return folders().first { it.id == id }
    }

    /**
     * Removes a folder and the files that no other folder holds and that the listener did not add
     * by hand.
     */
    @Synchronized fun removeFolder(id: String) {
        val covers = mutableListOf<String?>()
        atomically {
            val db = writableDatabase
            // The files go in one step for the whole folder. A step for each file searches the
            // tables that hold no index on the song once for every file.
            db.execSQL("CREATE TEMP TABLE removing (id TEXT PRIMARY KEY)")
            db.execSQL(
                "INSERT INTO removing SELECT track_id FROM folder_tracks WHERE folder_id=? " +
                    "AND track_id NOT IN (SELECT track_id FROM folder_tracks WHERE folder_id<>?) " +
                    "AND track_id NOT IN (SELECT track_id FROM local_sources WHERE direct=1)",
                arrayOf(id, id)
            )
            db.rawQuery(
                "SELECT payload FROM tracks WHERE id IN (SELECT id FROM removing)",
                null
            ).use { rows -> while (rows.moveToNext()) covers.add(track(rows)?.artwork) }
            val others = db.rawQuery(
                "SELECT id FROM removing WHERE substr(id, 1, ${DEVICE_ID_PREFIX.length})<>?",
                arrayOf(DEVICE_ID_PREFIX)
            ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
            // A song of the service keeps its place in the library and loses its file only.
            others.forEach(::removeLocalTrack)
            db.execSQL(
                "DELETE FROM removing WHERE substr(id, 1, ${DEVICE_ID_PREFIX.length})<>?",
                arrayOf(DEVICE_ID_PREFIX)
            )
            db.execSQL("DELETE FROM playlist_tracks WHERE track_id IN (SELECT id FROM removing)")
            db.execSQL("DELETE FROM local_sources WHERE track_id IN (SELECT id FROM removing)")
            db.execSQL("DELETE FROM tracks WHERE id IN (SELECT id FROM removing)")
            // The files of the folder are in no other folder, so removing it takes its rows of
            // folder_tracks with it.
            db.delete("local_folders", "id=?", arrayOf(id))
            db.execSQL("DROP TABLE removing")
        }
        removeCoversIfUnused(covers)
        revision.value++
    }

    /**
     * Deletes the pictures of the artwork folder that no track uses any more. The tracks are read
     * once for all pictures, and a track may point at a picture outside that folder, which stays.
     */
    private fun removeCoversIfUnused(addresses: Collection<String?>) {
        val files = addresses.mapNotNull { address -> address?.let { Uri.parse(it).path } }
            .map(::File).filter { it.parentFile == artworkDirectory }.associateBy { it.name }
        if (files.isEmpty()) return
        val used = mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT payload FROM tracks", null).use { rows ->
            while (rows.moveToNext() && used.size < files.size) {
                track(rows)?.artwork?.let { Uri.parse(it).lastPathSegment }?.let {
                    if (it in files) used.add(it)
                }
            }
        }
        files.filterKeys { it !in used }.values.forEach(File::delete)
    }

    @Synchronized fun folderTrackIds(id: String): Set<String> = readableDatabase.rawQuery(
        "SELECT track_id FROM folder_tracks WHERE folder_id=?",
        arrayOf(id)
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun otherFolderTrackIds(id: String): Set<String> = readableDatabase.rawQuery(
        "SELECT track_id FROM folder_tracks WHERE folder_id<>?",
        arrayOf(id)
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    /** The ids of every file that a folder holds. */
    @Synchronized fun folderFileIds(): Set<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT track_id FROM folder_tracks",
        null
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    /** The folder that holds a file, or null for a file that the listener added by hand. */
    @Synchronized fun folderOf(trackId: String): LocalFolder? = readableDatabase.rawQuery(
        "SELECT f.id, f.uri, f.name, f.scanned_at, f.track_count FROM local_folders f JOIN folder_tracks t ON t.folder_id=f.id WHERE t.track_id=? LIMIT 1",
        arrayOf(trackId)
    ).use {
        if (it.moveToFirst()) {
            LocalFolder(
                it.getString(0),
                it.getString(1),
                it.getString(2),
                it.getLong(3),
                it.getInt(4)
            )
        } else {
            null
        }
    }

    /**
     * Stores the result of a scan. With [complete] set, files that the folder held before and no
     * longer holds are removed from the library. An incomplete scan, one that could not read every
     * folder, only adds files.
     */
    @Synchronized fun recordScan(
        id: String,
        found: Set<String>,
        complete: Boolean = true,
        at: Long = System.currentTimeMillis()
    ) {
        val previous = folderTrackIds(id)
        if (complete) {
            val keep = found + otherFolderTrackIds(id) + directTrackIds()
            (previous - keep).forEach(::removeLocal)
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (complete) db.delete("folder_tracks", "folder_id=?", arrayOf(id))
            found.forEach {
                db.insertWithOnConflict(
                    "folder_tracks",
                    null,
                    ContentValues().apply {
                        put("folder_id", id)
                        put("track_id", it)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE
                )
            }
            val count = if (complete) found.size else folderTrackIds(id).size
            db.update(
                "local_folders",
                ContentValues().apply {
                    put("scanned_at", at)
                    put("track_count", count)
                },
                "id=?",
                arrayOf(id)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        revision.value++
    }

    // The documents that files came from. A file that was found twice, by hand and by a scan, is
    // still one track.

    @Synchronized fun sourceFor(key: String): LocalSource? = readableDatabase.rawQuery(
        "SELECT track_id, modified, size, version, direct FROM local_sources WHERE key=?",
        arrayOf(key)
    ).use {
        if (it.moveToFirst()) {
            LocalSource(
                key,
                it.getString(0),
                it.getLong(1),
                it.getLong(2),
                it.getInt(3),
                it.getInt(4) == 1
            )
        } else {
            null
        }
    }

    @Synchronized fun recordSource(source: LocalSource) {
        writableDatabase.insertWithOnConflict(
            "local_sources",
            null,
            ContentValues().apply {
                put("key", source.key)
                put("track_id", source.trackId)
                put("modified", source.modified)
                put("size", source.size)
                put("version", source.version)
                put("direct", if (source.direct) 1 else 0)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun directTrackIds(): Set<String> = readableDatabase.rawQuery(
        "SELECT track_id FROM local_sources WHERE direct=1",
        null
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    /** The files that were read by an older version of the importer, or not read at all. */
    @Synchronized fun outdatedFiles(version: Int): List<Track> = readableDatabase.rawQuery(
        "SELECT DISTINCT s.track_id FROM local_sources s JOIN tracks t ON t.id=s.track_id WHERE s.version<?",
        arrayOf(version.toString())
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) get(cursor.getString(0))?.let(::add) }
    }

    /** Whether a file was added by hand. */
    @Synchronized fun isDirect(trackId: String): Boolean = trackId in directTrackIds()

    companion object {
        /** The last listener of a library that nobody has signed in to yet, see [listener]. */
        const val NOBODY = ""
    }
}

/**
 * How a file entered the library. [modified] and [size] come from the document provider and tell
 * whether the file changed.
 */
data class LocalSource(
    val key: String,
    val trackId: String,
    val modified: Long,
    val size: Long,
    val version: Int,
    val direct: Boolean
)

/** A folder on the device that holds music. [scannedAt] is zero until the first scan finishes. */
data class LocalFolder(
    val id: String,
    val uri: String,
    val name: String,
    val scannedAt: Long,
    val trackCount: Int
)
