package io.github.yyan115.opentune.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.DEVICE_ID_PREFIX
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDeviceId
import io.github.yyan115.opentune.core.wellFormed
import io.github.yyan115.opentune.playback.SavedQueueFiles
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The signs of a stored answer that are read in one go. A sign takes up to four bytes, and Android
 * reads two megabytes at most.
 */
private const val CACHE_PART = 400_000

/** The chars of a playlist name that are read at most, a longer one is cut, as for a song. */
private const val LONGEST_NAME = 100_000

/**
 * The bytes of a stored song that are read at most. Android stops an app that reads a row of two
 * megabytes, and a longer one, which an earlier version took from a backup, is left out.
 */
private const val LONGEST_SONG = 1_800_000

/** The stored text of a song, or nothing when it is too long to be read. */
private const val SONG =
    "CASE WHEN LENGTH(CAST(payload AS BLOB))<=$LONGEST_SONG THEN payload END AS payload"

/** The rows of the stored answers that belong to no account. */
// SQLite takes this many values in one request on every Android version.
private const val IDS_PER_REQUEST = 500

internal const val SHARED = "shared"
private const val LISTENER = "listener"
private const val LEAVING = "leaving"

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

class LibraryStore internal constructor(
    context: Context,
    databaseName: String,
    private val damage: LibraryDamage
) : SQLiteOpenHelper(context, databaseName, null, LIBRARY_VERSION, damage) {
    constructor(context: Context, databaseName: String = "library.db") :
        this(context, databaseName, LibraryDamage.of(context, databaseName))

    private val appContext = context.applicationContext
    private val artworkDirectory = File(context.applicationContext.filesDir, "artwork")
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    /** The song lists that were stored since the older ones were judged last. */
    internal val songListsStored = AtomicInteger()

    /**
     * Held while a file takes the song that waits for it, and while a restore looks for the files
     * of its songs. Take it before the lock of the library, never inside a change of the library.
     */
    val filing = Any()

    private val waiting = WaitingSongs { readableDatabase }

    /** Whether something may be missing after a damage, and the listener has not been told yet. */
    val damaged: Boolean get() = damage.untold

    /** Whether the library is damaged and closed until its repair, see [LibraryDamage]. */
    val waits: Boolean get() = damage.waits

    /** Called when a library that was damaged is in use again. */
    internal var repaired: () -> Unit = {}

    /** The database that was opened last. */
    private var opened: SQLiteDatabase? = null

    init {
        damage.found = { revision.value++ }
    }

    fun damageTold() = damage.told()

    /** Has what watches the library read it again, such as after a reading that failed. */
    internal fun askForReading() {
        revision.value++
    }

    /** Removes the damaged files that nothing came out of. */
    fun forgetDamaged() = damage.forgetKept()

    // Every read and every write gets its database here.
    override fun getReadableDatabase(): SQLiteDatabase = usable { super.getReadableDatabase() }

    override fun getWritableDatabase(): SQLiteDatabase = usable { super.getWritableDatabase() }

    @Synchronized
    private fun usable(open: () -> SQLiteDatabase): SQLiteDatabase {
        repairIfDamaged()
        return try {
            open()
        } catch (error: SQLiteDatabaseCorruptException) {
            //noinspection SilentCatch: the damage was written when Android reported it
            repairIfDamaged()
            open()
        }
    }

    private fun repairIfDamaged() {
        // A change that runs ends in the file that it began in.
        if (!damage.waits || opened?.let { it.isOpen && it.inTransaction() } == true) return
        close()
        damage.repair(appContext.getString(R.string.type_playlist), ::onCreate)
        runCatching { recordLostDownloads(appContext) }
            .onFailure { appContext.logFault(Fault.LIBRARY_DAMAGED, "downloads not recorded", it) }
        revision.value++
        repaired()
    }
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
    }
    override fun onConfigure(db: SQLiteDatabase) {
        opened = db
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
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
     * found in a folder. The places of the file in playlists, its plays and its heart pass to the
     * download, and the file track goes. A heart that a song of TIDAL gets this way waits to be
     * sent for [account], as after a tap, or the next sync would take it away. Returns how many it
     * joined.
     */
    @Synchronized fun mergeFilesIntoDownloads(account: () -> String = { "" }): Int {
        val into = readableDatabase.rawQuery(
            "SELECT s.track_id, d.track_id FROM local_sources s JOIN download_files d ON d.key=s.key WHERE s.track_id<>d.track_id",
            null
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
            }
        }.filterValues { get(it) != null }
        if (into.isEmpty()) return 0
        val covers = atomically {
            val covers = into.keys.map { get(it)?.artwork }
            val hearted = into.filter { (file, download) ->
                !isDeviceId(download) && isFavorite(file) && !isFavorite(download)
            }
            if (hearted.isNotEmpty()) {
                val listener = account()
                hearted.values.forEach { queueFavorite(listener, it, true) }
            }
            absorb(into)
            covers
        }
        removeCoversIfUnused(covers)
        return into.size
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
        if (kind.startsWith("release:")) songListsStored.incrementAndGet()
    }

    /** The kinds of the answers that are kept for [account] and start with [prefix]. */
    @Synchronized fun cacheKinds(account: String, prefix: String): List<String> {
        val kinds = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT kind FROM cloud_cache WHERE account=? AND kind LIKE ?",
            arrayOf(account, "$prefix%")
        ).use { rows -> while (rows.moveToNext()) kinds.add(rows.getString(0)) }
        return kinds
    }

    /**
     * Keeps only the [keep] most recently written cache entries whose kind starts with [prefix]. An
     * entry dated ahead of the clock was written while the clock was wrong, and counts as old.
     */
    @Synchronized fun pruneCache(prefix: String, keep: Int) {
        writableDatabase.execSQL(
            "DELETE FROM cloud_cache WHERE kind LIKE ? AND rowid NOT IN " +
                "(SELECT rowid FROM cloud_cache WHERE kind LIKE ? " +
                "ORDER BY CASE WHEN updated > ? THEN 0 ELSE updated END DESC LIMIT ?)",
            arrayOf<Any>("$prefix%", "$prefix%", System.currentTimeMillis(), keep)
        )
    }

    @Synchronized fun cacheAge(account: String, kind: String): Long = readableDatabase.rawQuery(
        "SELECT updated FROM cloud_cache WHERE account=? AND kind=?",
        arrayOf(account, kind)
    ).use {
        // A time ahead of the clock was written while the clock was wrong, and counts as old.
        val age = if (it.moveToFirst()) System.currentTimeMillis() - it.getLong(0) else -1
        if (age >= 0) age else Long.MAX_VALUE
    }

    @Synchronized fun clearCache(account: String) {
        writableDatabase.delete("cloud_cache", "account=?", arrayOf(account))
    }

    /**
     * Removes the answers of TIDAL that are kept for [account]. The songs of [saved], which are on
     * the device, stay marked as saved, and no other song of TIDAL does. All of it happens, or
     * nothing.
     */
    @Synchronized fun forgetAccount(account: String, saved: List<Track>) = atomically {
        saved.forEach { setFavorite(it, true) }
        // A song of the listener stays saved, also while its file is missing.
        clearFavorites(favorites().filterNot { it.onDevice || it.isFile }.map(Track::id))
        clearCache(account)
        // No request is on its way after a sign-out, and the numbers name the account.
        heartChanges.clear()
    }

    /**
     * The account that signed in last, or null when the library does not say. Version 0.8.5 and
     * earlier did not keep it. It outlives a sign-out.
     */
    @Synchronized fun listener(): String? = cache(SHARED, LISTENER)

    /**
     * Whether something in the library can only come from a sign-in to TIDAL on this phone: a
     * record of the file of a download, a change of the saved songs that waits, an answer that was
     * kept for an account, or lyrics. A restored backup, a heart and a setting leave none of
     * these. A song that names the address of a download is no sign by itself, because version
     * 0.8.5 and earlier restored the address of another phone. A download that waits is no sign,
     * because it waits for its listener also after their session has ended.
     */
    @Synchronized fun hadAccount(): Boolean = readableDatabase.rawQuery(
        "SELECT EXISTS (SELECT 1 FROM download_files) " +
            "OR EXISTS (SELECT 1 FROM pending_favorites) " +
            "OR EXISTS (SELECT 1 FROM cloud_cache WHERE account<>? OR kind LIKE 'lyrics:%')",
        arrayOf(SHARED)
    ).use { it.moveToFirst() && it.getInt(0) == 1 }

    /**
     * The one account whose kept answers are here, or null when there are those of no account or
     * of several. A change of the saved songs that waits is no proof, because it outlives a
     * sign-out of an earlier version.
     */
    @Synchronized fun onlyAccount(): String? = readableDatabase.rawQuery(
        "SELECT DISTINCT account FROM cloud_cache WHERE account<>?",
        arrayOf(SHARED)
    ).use { if (it.count == 1 && it.moveToFirst()) it.getString(0) else null }

    /** The note of a sign-out that has not come to its end, see SignOutNote, or null. */
    @Synchronized fun leaving(): String? = cache(SHARED, LEAVING)

    /** Keeps the [note] of a sign-out that began, until [left]. */
    @Synchronized fun leave(note: String) = cache(SHARED, LEAVING, note)

    /** Removes the note of a sign-out that came to its end. */
    @Synchronized fun left() {
        writableDatabase.delete("cloud_cache", "account=? AND kind=?", arrayOf(SHARED, LEAVING))
    }

    /**
     * Keeps [account] as the one that signed in last. When the one before may be [another] one, no
     * song of TIDAL is marked as saved any more, no answer that was kept for another account
     * stays, and the listens that wait for ListenBrainz go unless [keepListens] says that their
     * login stays. All of it happens, or nothing.
     */
    @Synchronized
    fun changeListener(account: String, another: Boolean, keepListens: Boolean = false) =
        atomically {
            if (another) {
                clearFavorites(favorites().filterNot(Track::isFile).map(Track::id))
                if (!keepListens) clearScrobbles()
                val others = "account NOT IN (?,?)"
                writableDatabase.delete("cloud_cache", others, arrayOf(SHARED, account))
            }
            cache(SHARED, LISTENER, account)
        }

    /** Removes the listens that wait for ListenBrainz. */
    @Synchronized fun clearScrobbles() {
        writableDatabase.delete("pending_scrobbles", null, null)
    }

    // The number of the last change of each saved song that waits. An answer of TIDAL ends the
    // change that it was sent for, and not one that was made while it was on its way.
    private val heartChanges = HashMap<Pair<String, String>, Long>()
    private var lastHeartChange = 0L

    @Synchronized fun changeOfHeart(account: String, trackId: String): Long =
        heartChanges[account to trackId] ?: 0

    /** The saved songs of [account] that wait for TIDAL, and the number of the change of each. */
    @Synchronized
    fun waitingHearts(account: String): Pair<Map<String, Boolean>, Map<String, Long>> {
        val waiting = pendingFavorites(account)
        return waiting to waiting.keys.associateWith { changeOfHeart(account, it) }
    }

    @Synchronized fun queueFavorite(account: String, trackId: String, favorite: Boolean) {
        if (account.isBlank()) return
        heartChanges[account to trackId] = ++lastHeartChange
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

    /**
     * Ends the waiting [change] that TIDAL refused for good. A song that could not be saved is not
     * shown as saved, unless a newer change of it waits now.
     */
    @Synchronized
    fun favoriteRefused(account: String, trackId: String, favorite: Boolean, change: Long) {
        if (change != changeOfHeart(account, trackId)) return
        favoriteSynced(account, trackId, favorite, change)
        if (favorite) get(trackId)?.let { setFavorite(it, false) }
    }

    /** Ends the waiting [change] that TIDAL answered, unless a newer one of the song waits now. */
    @Synchronized fun favoriteSynced(
        account: String,
        trackId: String,
        favorite: Boolean,
        change: Long = changeOfHeart(account, trackId)
    ) {
        if (change != changeOfHeart(account, trackId)) return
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
        db.inTransaction {
            db.insertWithOnConflict("tracks", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            db.update("tracks", values, "id=?", arrayOf(track.id))
        }
        waiting.stored(merged)
        revision.value++
    }

    /**
     * Stores what a copy of a song says, such as one of the queue or of a list on a screen. The
     * file of a song is the library's: a copy that was taken before the file changed never brings
     * an old address back, and a file that has left the library stays out. A song of the listener
     * is described by its file, so its copy changes nothing.
     */
    internal fun saveCopy(track: Track) {
        val stored = get(track.id)
        when {
            stored == null && track.isFile && track.onDevice -> Unit

            stored == null -> save(track)

            !track.isFile -> save(
                track.copy(
                    localUri = stored.localUri,
                    quality = stored.quality,
                    // The date of a song on the device is the day on which it came there, and not
                    // the time at which a list of TIDAL was read or the day of its heart.
                    addedAt = if (stored.onDevice) stored.addedAt else track.addedAt
                )
            )
        }
    }

    /**
     * Saves [track] with the file that a download became and records the file under [key], in one
     * step: both are stored, or neither.
     */
    @Synchronized fun saveDownload(track: Track, key: String) = atomically {
        // A download that comes to the device has the date of today. A song that was there, such
        // as one that moves out of the storage of the app, keeps its date.
        val there = get(track.id)?.takeIf { it.onDevice }
        save(track.copy(addedAt = there?.addedAt ?: System.currentTimeMillis()))
        recordDownloadFile(key, track.id)
    }

    /**
     * Stores many tracks in one step, keeping the copies that are already stored. Used for browse
     * lists.
     */
    @Synchronized fun saveAll(tracks: List<Track>) {
        val db = writableDatabase
        db.inTransaction {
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
                waiting.stored(track)
            }
        }
    }

    private val unreadable = HashSet<String>()

    /** Writes that an entry of this database cannot be read. [what] names the kind of the entry. */
    @WritesLog
    internal fun logUnreadable(what: String, error: Exception) =
        appContext.logFault(Fault.LIBRARY_UNREADABLE, what, error)

    /**
     * The song of an entry, or null when the entry cannot be read. It is written once, and the rest
     * of the library stays in use.
     */
    private fun track(row: Cursor): Track? {
        val text = row.getString(0)
        if (text == null) {
            if (unreadable.add("")) {
                logUnreadable("stored song", IllegalStateException("A song is too long to be read"))
            }
            return null
        }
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

    /** The songs of a restored backup that wait for a file of [size] bytes. */
    @Synchronized fun missingSongs(size: Long): List<Track> = if (size <= 0) {
        emptyList()
    } else {
        waiting.of(size).mapNotNull(::get).filter { it.isMissingFile && it.fileSize == size }
    }

    /** The ids of the songs of the listener that the history holds. */
    @Synchronized fun playedFiles(): List<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT track_id FROM plays WHERE track_id LIKE ?",
        arrayOf("$DEVICE_ID_PREFIX%")
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    @Synchronized fun get(id: String): Track? =
        readableDatabase.rawQuery("SELECT $SONG FROM tracks WHERE id=?", arrayOf(id)).use {
            if (it.moveToFirst()) track(it) else null
        }

    /** The songs of [ids] that the library holds, read with few requests. */
    @Synchronized fun songs(ids: Collection<String>): List<Track> = ids.chunked(
        IDS_PER_REQUEST
    ).flatMap { part ->
        readableDatabase.rawQuery(
            "SELECT $SONG FROM tracks WHERE id IN (${part.joinToString(",") { "?" }})",
            part.toTypedArray()
        ).use { rows -> buildList { while (rows.moveToNext()) track(rows)?.let(::add) } }
    }

    /**
     * Writes songs that the library holds anew, with one statement for all of them, because a save
     * of each one reads it first, which takes long for thousands. It runs inside a change of the
     * library.
     */
    internal fun rewrite(songs: Collection<Track>) {
        writableDatabase.compileStatement("UPDATE tracks SET payload=? WHERE id=?").use { update ->
            for (song in songs) {
                update.bindString(1, JsonCodec.storeTrack(song))
                update.bindString(2, song.id)
                val _ = update.executeUpdateDelete()
            }
        }
    }

    /** The ids of every song of a file of the listener. */
    @Synchronized fun deviceSongIds(): Set<String> = readableDatabase.rawQuery(
        "SELECT id FROM tracks WHERE id LIKE ?",
        arrayOf("$DEVICE_ID_PREFIX%")
    ).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } }

    @Synchronized fun localTracks(): List<Track> = queryTracks(
        "SELECT $SONG FROM tracks WHERE payload LIKE '%\"localUri\"%' ORDER BY rowid DESC"
    ).filter(Track::onDevice).sortedByDescending(Track::addedAt)

    @Synchronized fun favorites(): List<Track> =
        queryTracks("SELECT $SONG FROM tracks WHERE favorite=1 ORDER BY rowid DESC")

    @Synchronized fun recent(): List<Track> =
        queryTracks("SELECT $SONG FROM tracks WHERE played>0 ORDER BY played DESC LIMIT 30")

    @Synchronized fun isFavorite(id: String): Boolean =
        readableDatabase.rawQuery("SELECT favorite FROM tracks WHERE id=?", arrayOf(id)).use {
            it.moveToFirst() && it.getInt(0) == 1
        }

    @Synchronized fun setFavorite(track: Track, favorite: Boolean) {
        saveCopy(track)
        writableDatabase.update(
            "tracks",
            ContentValues().apply { put("favorite", if (favorite) 1 else 0) },
            "id=?",
            arrayOf(track.id)
        )
        revision.value++
    }

    /** Marks the songs of [account] whose save still waits for TIDAL. */
    @Synchronized fun markWaiting(account: String) = atomically {
        pendingFavorites(account).filterValues { it }.keys
            .forEach { id -> get(id)?.let { setFavorite(it, true) } }
    }

    /** Marks the tracks as not saved. The tracks stay in the library. */
    @Synchronized fun clearFavorites(ids: Collection<String>) {
        val db = writableDatabase
        db.inTransaction {
            ids.forEach {
                db.update(
                    "tracks",
                    ContentValues().apply { put("favorite", 0) },
                    "id=?",
                    arrayOf(it)
                )
            }
        }
        revision.value++
    }

    @Synchronized fun played(track: Track) {
        saveCopy(track)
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
        saveCopy(track)
        writableDatabase.insertOrThrow(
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
        "SELECT $SONG, COUNT(*) c, SUM(p.listened_ms) FROM plays p " +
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
        "SELECT $SONG, p.played_at, p.listened_ms, p.id FROM plays p " +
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
        val looked = mutableSetOf<String>()
        db.inTransaction {
            for (entry in entries) {
                val id = entry.track.id
                val known = db.rawQuery(
                    "SELECT 1 FROM plays WHERE track_id=? AND played_at=?",
                    arrayOf(id, entry.playedAt.toString())
                ).use { it.moveToFirst() }
                // A repair of a damaged library can keep a play and lose its song. A song with
                // many plays is looked for, and stored, once for each part.
                if ((!known || (looked.add(id) && get(id) == null)) && saved.add(id)) {
                    saveCopy(entry.track)
                }
                if (!known) {
                    db.insertOrThrow(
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
        }
        return added
    }

    @Synchronized fun hasPlay(id: String, at: Long): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM plays WHERE track_id=? AND played_at=?",
        arrayOf(id, at.toString())
    ).use { it.moveToFirst() }

    /**
     * Gives the plays of the song [from], which left the library, to the song [to] that a restore
     * has for it.
     */
    @Synchronized fun movePlays(from: String, to: String) {
        writableDatabase.execSQL("UPDATE plays SET track_id=? WHERE track_id=?", arrayOf(to, from))
    }

    @Synchronized fun moveInPlaylist(playlistId: String, from: Int, to: Int) {
        val ids = readableDatabase.rawQuery(
            "SELECT track_id FROM playlist_tracks WHERE playlist_id=? ORDER BY position",
            arrayOf(playlistId)
        ).use { buildList { while (it.moveToNext()) add(it.getString(0)) } }.toMutableList()
        if (from !in ids.indices || to !in ids.indices || from == to) return
        ids.add(to, ids.removeAt(from))
        val db = writableDatabase
        db.inTransaction {
            ids.forEachIndexed { position, id ->
                db.update(
                    "playlist_tracks",
                    ContentValues().apply { put("position", position) },
                    "playlist_id=? AND track_id=?",
                    arrayOf(playlistId, id)
                )
            }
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
     * latest play first. A play that lies ahead of the clock does not count, because it would keep
     * its track out until that time.
     */
    @Synchronized
    fun excludedSince(sinceMs: Long): List<Pair<String, Long>> = readableDatabase.rawQuery(
        "SELECT p.track_id, MAX(p.played_at) FROM plays p " +
            "LEFT JOIN repeat_releases r ON r.track_id=p.track_id " +
            "WHERE p.played_at BETWEEN ? AND ? " +
            "AND (r.released_at IS NULL OR p.played_at>r.released_at) " +
            "GROUP BY p.track_id ORDER BY MAX(p.played_at) DESC",
        arrayOf(sinceMs.toString(), System.currentTimeMillis().toString())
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
    @Synchronized
    @IgnorableReturnValue
    fun <T> atomically(writes: () -> T): T {
        val db = writableDatabase
        val result = db.inTransaction {
            writes()
        }
        revision.value++
        return result
    }

    @Synchronized fun clearHistory() {
        atomically {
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
        writableDatabase.insertOrThrow(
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
        if (!used) {
            // A picture that stays takes room and is shown nowhere.
            val _ = file.delete()
        }
    }

    /**
     * Gives each song of the keys of [pictures] its picture, and deletes the old ones that no song
     * uses. The songs are stored by parts, so that a reader does not wait for all of them, and the
     * old pictures are looked for once for all songs.
     */
    fun changeArtwork(pictures: Map<String, String>) {
        if (pictures.isEmpty()) return
        val old = pictures.keys.chunked(IDS_PER_REQUEST).flatMap { part ->
            atomically {
                val songs = songs(part)
                rewrite(songs.map { it.copy(artwork = pictures[it.id]) })
                songs.map { it.artwork }
            }
        }
        removeCoversIfUnused(old, keepQueued = true)
    }

    @Synchronized fun removeLocal(id: String) {
        val cover = get(id)?.artwork
        removeLocalTrack(id)
        removeCoverIfUnused(cover)
    }

    private fun removeLocalTrack(id: String) {
        if (isDeviceId(id)) {
            writableDatabase.inTransaction {
                writableDatabase.delete("playlist_tracks", "track_id=?", arrayOf(id))
                writableDatabase.delete("local_sources", "track_id=?", arrayOf(id))
                writableDatabase.delete("folder_tracks", "track_id=?", arrayOf(id))
                writableDatabase.delete("tracks", "id=?", arrayOf(id))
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
        "SELECT id, SUBSTR(title,1,$LONGEST_NAME) FROM playlists " +
            "ORDER BY title COLLATE NOCASE",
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
        saveCopy(track)
        // The file of the song is gone, and the listener must not take it for added.
        if (track.isFile && get(track.id) == null) {
            throw ServiceException(404, "The file is not in the library", Problem.TRACK_MISSING)
        }
        val db = writableDatabase
        db.inTransaction {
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
        }
        revision.value++
    }

    @Synchronized fun playlistTracks(id: String): List<Track> = readableDatabase.rawQuery(
        "SELECT $SONG FROM tracks t JOIN playlist_tracks p ON t.id=p.track_id WHERE p.playlist_id=? ORDER BY p.position",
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
     * by hand, and gives the ids of those files.
     */
    @Synchronized
    @IgnorableReturnValue
    fun removeFolder(id: String): List<String> {
        var files = emptyList<String>()
        val covers = atomically {
            val gone = writableDatabase.rawQuery(
                "SELECT track_id FROM folder_tracks WHERE folder_id=? " +
                    "AND track_id NOT IN (SELECT track_id FROM folder_tracks WHERE folder_id<>?) " +
                    "AND track_id NOT IN (SELECT track_id FROM local_sources WHERE direct=1)",
                arrayOf(id, id)
            ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
            // A folder that was renamed and picked again has the same files in its new entry.
            val moved = followToTheSongsThatStay(gone)
            val covers = takeOut(gone - moved.followed) + moved.pictures
            files = gone.filter(::isDeviceId)
            // A file that the player cannot read has a record and no song. The next scan of another
            // folder makes the ones that it needs again.
            writableDatabase.execSQL(
                "DELETE FROM local_sources WHERE track_id NOT IN (SELECT id FROM tracks)"
            )
            // The files of the folder are in no other folder, so removing it takes its rows of
            // folder_tracks with it.
            writableDatabase.delete("local_folders", "id=?", arrayOf(id))
            covers
        }
        removeCoversIfUnused(covers)
        return files
    }

    /**
     * Takes the songs of [ids] out of the library and gives the addresses of their pictures. A song
     * of the service keeps its place in the library and loses its file only. The files go in one
     * step for all of them: a step for each one searches the tables that hold no index on the song
     * once for every song, and a list on the screen waited minutes for thousands of songs. [read]
     * holds songs that are read already.
     */
    private fun takeOut(
        ids: Collection<String>,
        read: Map<String, Track> = emptyMap()
    ): List<String?> {
        if (ids.isEmpty()) return emptyList()
        val db = writableDatabase
        db.execSQL("CREATE TEMP TABLE removing (id TEXT PRIMARY KEY)")
        db.compileStatement("INSERT OR IGNORE INTO removing VALUES (?)").use { insert ->
            for (song in ids) {
                insert.bindString(1, song)
                val _ = insert.executeInsert()
            }
        }
        // Reading thousands of songs takes a large part of the whole removal.
        val covers = if (read.keys.containsAll(ids)) {
            ids.map { read.getValue(it).artwork }
        } else {
            db.rawQuery(
                "SELECT $SONG FROM tracks WHERE id IN (SELECT id FROM removing)",
                null
            ).use { rows -> buildList { while (rows.moveToNext()) add(track(rows)?.artwork) } }
        }
        val others = db.rawQuery(
            "SELECT id FROM removing WHERE substr(id, 1, ${DEVICE_ID_PREFIX.length})<>?",
            arrayOf(DEVICE_ID_PREFIX)
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
        others.forEach(::removeLocalTrack)
        db.execSQL(
            "DELETE FROM removing WHERE substr(id, 1, ${DEVICE_ID_PREFIX.length})<>?",
            arrayOf(DEVICE_ID_PREFIX)
        )
        db.execSQL("DELETE FROM playlist_tracks WHERE track_id IN (SELECT id FROM removing)")
        db.execSQL("DELETE FROM folder_tracks WHERE track_id IN (SELECT id FROM removing)")
        db.execSQL("DELETE FROM local_sources WHERE track_id IN (SELECT id FROM removing)")
        db.execSQL("DELETE FROM tracks WHERE id IN (SELECT id FROM removing)")
        db.execSQL("DROP TABLE removing")
        return covers
    }

    /**
     * Deletes the pictures of the artwork folder that no track uses any more. The tracks are read
     * once for all pictures, and a track may point at a picture outside that folder, which stays.
     * With [keepQueued], a picture that the saved queue names stays as well, for songs that stay
     * in the queue with the address that their picture had.
     */
    @Synchronized
    private fun removeCoversIfUnused(addresses: Collection<String?>, keepQueued: Boolean = false) {
        val files = addresses.mapNotNull { address -> address?.let { Uri.parse(it).path } }
            .map(::File).filter { it.parentFile == artworkDirectory }.associateBy { it.name }
        if (files.isEmpty()) return
        val used = mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT $SONG FROM tracks", null).use { rows ->
            while (rows.moveToNext() && used.size < files.size) {
                track(rows)?.artwork?.let { Uri.parse(it).lastPathSegment }?.let {
                    if (it in files) used.add(it)
                }
            }
        }
        var unused = files.filterKeys { it !in used }
        if (keepQueued && unused.isNotEmpty()) {
            val queue = SavedQueueFiles(appContext).written
            unused = unused.filterKeys { it !in queue }
        }
        unused.values.forEach(File::delete)
    }

    /**
     * Deletes the pictures of the artwork folder that no song and not the saved queue names, such
     * as one that only the queue held or one that a stop of the app left behind. Only a file that
     * was written before [time] goes, so that an import that runs keeps its picture. The songs are
     * read by parts, so that a reader does not wait for all of them.
     */
    fun removeCoversLeftBefore(time: Long) {
        val old = artworkDirectory.listFiles().orEmpty().filter { it.lastModified() < time }
        if (old.isEmpty()) return
        val used = HashSet<String?>()
        for (part in songIds().chunked(IDS_PER_REQUEST)) {
            val songs = songs(part)
            // Nobody knows the picture of a song that cannot be read, so all pictures stay.
            if (songs.size < part.size) return
            songs.forEach { song -> used.add(song.artwork?.let { Uri.parse(it).lastPathSegment }) }
        }
        val queue = SavedQueueFiles(appContext).written
        CoverFiles.deleteWrittenBefore(old.filter { it.name !in used && it.name !in queue }, time)
    }

    @Synchronized private fun songIds(): List<String> = readableDatabase.rawQuery(
        "SELECT id FROM tracks",
        null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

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

    @Synchronized fun hasPlaylist(id: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM playlists WHERE id=?", arrayOf(id)).use {
            it.moveToFirst()
        }

    @Synchronized fun hasFolder(id: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM local_folders WHERE id=?", arrayOf(id)).use {
            it.moveToFirst()
        }

    /**
     * Notes that a scan found the song of [trackId] in the folder [id], so that a removal of the
     * folder takes it out. A folder that was removed takes no song.
     */
    @Synchronized fun addToFolder(id: String, trackId: String) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO folder_tracks SELECT id, ? FROM local_folders WHERE id=?",
            arrayOf(trackId, id)
        )
    }

    /**
     * Stores the result of a scan and gives the addresses of files that were added by hand and are
     * read no more. With [complete] set, a song whose file the folder held before and no longer
     * holds follows its file to where it is now, or leaves the library. An incomplete scan, one
     * that could not read every folder, only adds files. [fresh] holds the songs that the library
     * did not hold before the scan, as the scan stored them.
     */
    @Synchronized
    @IgnorableReturnValue
    fun recordScan(
        id: String,
        found: Set<String>,
        complete: Boolean = true,
        at: Long = System.currentTimeMillis(),
        fresh: Map<String, Track> = emptyMap()
    ): List<String> {
        var pictures = emptyList<String?>()
        val byHand = atomically {
            // A scan can end after its folder was removed.
            if (!hasFolder(id)) return@atomically emptyList()
            val db = writableDatabase
            // A file that a complete scan no longer finds where it was can lie in another place
            // now, also one that the listener had added by hand.
            val held = if (complete) folderTrackIds(id) else emptySet()
            // Most scans find what the folder holds, and such a scan changes no row of it.
            val unchanged = complete && held == found
            val lost = if (complete && !unchanged) {
                held - (found + otherFolderTrackIds(id))
            } else {
                emptySet()
            }
            // A scan that lost nothing copies no set of thousands of ids.
            val moved =
                if (lost.isEmpty()) MovedFiles() else followMovedFiles(lost, found - lost, fresh)
            val present = if (moved.renamed.isEmpty()) {
                found
            } else {
                found.mapTo(LinkedHashSet()) { moved.renamed[it] ?: it }
            }
            pictures = takeOut(lost - moved.followed - directTrackIds(), moved.read) +
                moved.pictures
            if (!unchanged) {
                if (complete) db.delete("folder_tracks", "folder_id=?", arrayOf(id))
                present.forEach {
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
            }
            val count = if (complete) present.size else folderTrackIds(id).size
            db.update(
                "local_folders",
                ContentValues().apply {
                    put("scanned_at", at)
                    put("track_count", count)
                },
                "id=?",
                arrayOf(id)
            )
            moved.byHand
        }
        removeCoversIfUnused(pictures, keepQueued = true)
        return byHand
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

    internal fun directTrackIds(): Set<String> = readableDatabase.rawQuery(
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

    /** The key and the song of each record of a file of the provider [authority]. */
    @Synchronized fun recordsOf(authority: String): List<Pair<String, String>> {
        // Every key of the provider lies between these two.
        val bounds = arrayOf("$authority|", "$authority}")
        return readableDatabase.rawQuery(
            "SELECT key, track_id FROM local_sources WHERE key>=? AND key<?",
            bounds
        ).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1)) }
        }
    }

    /** Gives the record of a file another key, which takes the place of a record that has it. */
    @Synchronized fun moveRecord(from: String, to: String) {
        writableDatabase.execSQL(
            "UPDATE OR REPLACE local_sources SET key=? WHERE key=?",
            arrayOf(to, from)
        )
    }

    /** Whether a file was added by hand. */
    @Synchronized fun isDirect(trackId: String): Boolean = trackId in directTrackIds()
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
