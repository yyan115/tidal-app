package io.github.yyan115.opentune

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import io.github.yyan115.opentune.core.ArtworkSize
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Track
import java.io.File

/**
 * A text that the app keeps on the device and where it is. A row of a table has its [values] by
 * the names of the columns, and the bytes of a file have the rows or the values that are [inside].
 */
class Kept(
    val place: String,
    val text: String,
    val values: Map<String, String> = emptyMap(),
    val inside: List<Kept> = emptyList()
)

/**
 * Reads everything that the app keeps on the device: every row of every table of every database,
 * every value of every file of preferences, and the name and the bytes of every other file. It asks
 * the device what there is, so a place that is new needs no entry in any list.
 *
 * A database is read by its rows. What a removed row leaves in the file until something is written
 * over it is not read.
 */
class KeptPlaces(
    private val context: Context,
    /** Reads the secret of this name, which the file holds encrypted, or gives null without one. */
    private val secret: (name: String) -> String?
) {
    private val folders = listOfNotNull(
        context.dataDir,
        context.filesDir,
        context.cacheDir,
        context.noBackupFilesDir,
        context.getExternalFilesDir(null),
        context.externalCacheDir
    )

    fun all(): List<Kept> {
        // On a phone most of these folders are in the first one.
        val files = folders.flatMap { folder ->
            folder.walkTopDown().filter(File::isFile).map { it to it.relativeTo(folder).path }
        }.distinctBy { (file, _) -> file.path }
        return files.flatMap { (file, name) -> read(file, name) }
    }

    private fun read(file: File, name: String): List<Kept> {
        // A file can go while the search runs, such as the one that a database makes for a change.
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return emptyList()
        val text = String(bytes, Charsets.ISO_8859_1)
        val inside = when {
            text.startsWith(DATABASE) -> rows(file, name)

            // The latest changes of a database are in a file beside it, until they are moved over.
            file.name.endsWith(CHANGES) -> rows(File(file.path.removeSuffix(CHANGES)), name)

            file.parentFile?.name == PREFERENCES -> values(file.nameWithoutExtension)

            else -> emptyList()
        }
        val database = text.startsWith(DATABASE) || file.name.endsWith(CHANGES)
        val bytesOfFile = Kept("the bytes of $name", text, inside = inside)
        return inside + listOfNotNull(bytesOfFile.takeUnless { database }) +
            Kept("the name of $name", name)
    }

    private fun values(name: String) =
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all.map { (key, value) ->
            val text = if (name == SECRETS) secret(key) else value.toString()
            Kept("the preferences $name", "$key = $text", mapOf(key to text.orEmpty()))
        }

    private fun rows(file: File, name: String): List<Kept> =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)
                .use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
            tables.flatMap { table ->
                db.rawQuery("SELECT * FROM \"$table\"", null).use { rows ->
                    buildList {
                        while (rows.moveToNext()) {
                            val row = row(rows)
                            add(Kept("the table $table of $name", row.toString(), row))
                        }
                    }
                }
            }
        }

    private fun row(rows: Cursor) = (0 until rows.columnCount).associate { column ->
        rows.getColumnName(column) to when (rows.getType(column)) {
            Cursor.FIELD_TYPE_BLOB -> String(rows.getBlob(column), Charsets.ISO_8859_1)
            else -> rows.getString(column).orEmpty()
        }
    }

    private companion object {
        const val DATABASE = "SQLite format 3"
        const val CHANGES = "-wal"
        const val PREFERENCES = "shared_prefs"
        const val SECRETS = "private_session"
    }
}

/**
 * What stays when an account goes, each with the reason. Everything else of the account goes.
 * [songs] are the songs that the device keeps for one of these reasons, and [another] says that
 * another listener has signed in since then.
 */
class WhatStays(songs: Collection<Track>, private val another: Boolean) {
    private val ids = songs.mapTo(HashSet(), Track::id)

    /** The covers of these songs, at the sizes that the app loads. */
    private val covers = songs.mapNotNull(Track::artwork)
        .flatMap { listOfNotNull(it, ArtworkSize.large(it)) }.distinct()

    private class Reason(val why: String, val holds: (Kept) -> Boolean)

    private val reasons = listOf(
        Reason("the files, the plays and the playlists of the device name their songs") {
            tableOf(it) in tablesOfSongs && (it.values["track_id"] ?: it.values["id"]) in ids
        },
        Reason("a song that a car listed or a page played keeps its record, and no list shows it") {
            tableOf(it) == "tracks" && it.values["favorite"] == "0"
        },
        Reason("the words of a song belong to that song, and no page shows them without it") {
            tableOf(it) == "cloud_cache" && it.values["kind"].orEmpty().startsWith("lyrics:")
        },
        Reason("a playlist that was made on the device belongs to it") {
            tableOf(it) == "playlists"
        },
        Reason("a song that may play again belongs to the plays, which stay") {
            tableOf(it) == "repeat_releases"
        },
        Reason("a heart that waits names its account and is sent for no other one") {
            tableOf(it) == "pending_favorites"
        },
        Reason("the number of the last listener tells whether another one signs in") {
            tableOf(it) == "cloud_cache" && it.values["kind"] == "listener"
        },
        Reason("the same listener finds the login for ListenBrainz again") {
            !another && (
                tableOf(it) == "pending_scrobbles" || "scrobbleServer" in it.values ||
                    "scrobble_token" in it.values || "scrobble_server" in it.values
                )
        }
    )

    private val tablesOfSongs =
        setOf("tracks", "plays", "playlist_tracks", "repeat_releases", "download_files")

    private fun tableOf(kept: Kept) = kept.place.takeIf { it.startsWith("the table ") }
        ?.removePrefix("the table ")?.substringBefore(' ')

    private fun allows(kept: Kept): Boolean = reasons.any { it.holds(kept) }

    /** What is left of [kept] without the parts that stay for one of the reasons. */
    fun rest(kept: Kept): String {
        if (allows(kept)) return ""
        val stays = kept.inside.filter(::allows).flatMap { it.values.values }
            .filter { it.length >= NAMES_SOMETHING }.distinct().sortedByDescending(String::length) +
            covers
        val text = stays.fold(kept.text) { text, part -> text.replace(part, "") }
        // The debug log names the songs of its lines, and its page hides them at first.
        val isLog = kept.place.endsWith("events.log")
        return if (isLog) text.lines().joinToString("\n", transform = ::withoutSong) else text
    }

    private fun withoutSong(line: String) = line.split('\t').take(PARTS_BEFORE_SONG).joinToString()

    /** An object in memory that stays for one of the reasons. */
    fun allows(held: Any): Boolean = when (held) {
        is Track -> held.id in ids

        is LocalPlaylist -> true

        is String -> held in ids

        // A buffer of the network, which the next answer writes over.
        is okio.Buffer -> true

        // The media library and the library of the screens keep parts of what was there before
        // until something takes its place. What they show is read as a car and a listener read it.
        else -> librariesThatShow.any(held.javaClass.name::startsWith)
    }

    /** The path to a text in memory that stays for one of the reasons. */
    fun allowsPath(path: String): Boolean = !another && "Settings.scrobbleServer" in path

    private companion object {
        const val PARTS_BEFORE_SONG = 3
        val librariesThatShow = listOf("androidx.media3.", "androidx.compose.")

        /** A shorter value, such as a count, can stand anywhere in the bytes of a file. */
        const val NAMES_SOMETHING = 5
    }
}
