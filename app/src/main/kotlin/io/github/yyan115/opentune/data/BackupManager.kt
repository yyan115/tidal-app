package io.github.yyan115.opentune.data

import android.util.JsonReader
import android.util.JsonToken
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.BackupBounds
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ScrobbleServer
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDeviceId
import io.github.yyan115.opentune.core.wellFormed
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** A backup file that cannot be restored. [problem] tells the app which sentence to show. */
class BackupException(val problem: Problem, message: String) : IllegalArgumentException(message)

/**
 * Saves and restores what lives only on the device: settings, device playlists and listening
 * history. TIDAL data stays in the account, and account tokens, downloads and the audio of the
 * files of the listener are never included.
 */
@UnstableApi
class BackupManager(private val app: OpenTuneApp) {
    data class Summary(val playlists: Int, val plays: Int)

    private companion object {
        /** A backup nests four levels deep at most, so a file beyond this is no backup. */
        const val MAX_DEPTH = 8
    }

    /**
     * Writes the backup to [output] as one JSON object. The plays are the part that grows without
     * limit, so they are read from the library and written a page at a time, and the file is never
     * in memory whole.
     */
    fun write(output: OutputStream) {
        val settings = app.settings.state.value
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.write(
            """{"format":"opentune-backup","version":1,"createdAt":${System.currentTimeMillis()},"""
        )
        writer.write(""""settings":${settingsJson(settings)},""")
        val playlists = app.library.playlists()
        // The songs of the listener and their plays stand in lists of their own, which version
        // 0.8.5 passes over. Their audio is not in the backup.
        val saved = app.library.favorites().filter(Track::isFile).map(Track::id)
        val files = playlists.flatMap { it.trackIds }.filter(::isDeviceId).toSet() +
            app.library.playedFiles() + saved
        if (files.isNotEmpty()) writeFiles(writer, files)
        // The one that was stored first comes first, so that a restore keeps the order.
        if (saved.isNotEmpty()) writeSaved(writer, saved.asReversed())
        writer.write(""""playlists":[""")
        playlists.forEachIndexed { index, playlist ->
            if (index > 0) writer.write(",")
            writer.write(playlistJson(playlist).toString().wellFormed())
        }
        writer.write("],\"plays\":[")
        writePlays(writer, ofFiles = false) {
            JSONObject().put("track", JsonCodec.encodeBackupTrack(it.track))
        }
        if (files.isNotEmpty()) {
            writer.write("\n],\"ownPlays\":[")
            writePlays(writer, ofFiles = true) { JSONObject().put("song", it.track.id) }
        }
        writer.write("\n]}\n")
        writer.flush()
    }

    /** The songs of [files] as the backup names them, each with what tells its file apart. */
    private fun writeFiles(writer: Writer, files: Set<String>) {
        val facts = FileFacts(app)
        writer.write(""""ownSongs":[""")
        files.asSequence().mapNotNull(app.library::get).forEachIndexed { index, song ->
            // The picture of a file is in the folder of this phone.
            val named = facts.of(song).copy(artwork = null)
            writer.write(if (index == 0) "\n" else ",\n")
            writer.write(JsonCodec.encodeBackupTrack(named).toString().wellFormed())
        }
        writer.write("\n],")
    }

    /** The songs of the listener's own files that are saved, by their ids. */
    private fun writeSaved(writer: Writer, ids: List<String>) {
        val songs = ids.map { JSONObject().put("song", it) }
        writer.write(""""ownFavorites":${JSONArray(songs).toString().wellFormed()},""")
    }

    private fun playlistJson(playlist: LocalPlaylist): JSONObject {
        val songs = app.library.playlistTracks(playlist.id)
        val others = songs.filterNot { it.isFile }.map(JsonCodec::encodeBackupTrack)
        val own = songs.withIndex().filter { it.value.isFile }
            .map { JSONObject().put("at", it.index).put("song", it.value.id) }
        val json = JSONObject().put("title", playlist.title).put("tracks", JSONArray(others))
        if (own.isNotEmpty()) json.put("ownSongs", JSONArray(own))
        return json
    }

    /** The plays of the files of the listener, or all others, one a line and a page at a time. */
    private fun writePlays(
        writer: Writer,
        ofFiles: Boolean,
        song: (LibraryStore.PlayEntry) -> JSONObject
    ) {
        var first = true
        var page = app.library.playsAfter(0, PLAY_PAGE)
        while (page.rows > 0) {
            for (play in page.plays.filter { it.track.isFile == ofFiles }) {
                writer.write(if (first) "\n" else ",\n")
                first = false
                writer.write(
                    song(play).put("playedAt", play.playedAt).put("listenedMs", play.listenedMs)
                        .toString().wellFormed()
                )
            }
            page = app.library.playsAfter(page.last, PLAY_PAGE)
        }
    }

    private fun settingsJson(settings: Settings) = JSONObject().apply {
        put("quality", settings.quality.name)
        put("mobileQuality", settings.mobileQuality.name)
        put("downloadOnWifi", settings.downloadOnWifi)
        put("theme", settings.theme)
        put("normalization", settings.normalization)
        put("equalizer", settings.equalizer)
        put("equalizerLevels", JSONArray(settings.equalizerLevels))
        put("bitPerfect", settings.bitPerfect)
        put("allowAiContent", settings.allowAiContent)
        put("downloadSaved", settings.downloadSaved)
        put("downloadPlayed", settings.downloadPlayed)
        put("scrobble", settings.scrobble)
        put("scrobbleServer", settings.scrobbleServer)
        put("equalizerCustom", JSONArray(settings.equalizerCustom))
        put("equalizerUsesCustom", settings.equalizerUsesCustom)
        put("autoplay", settings.autoplay)
        put("avoidRepeatMinutes", settings.avoidRepeatMinutes)
        put("visualizer", settings.visualizer)
        put("checkUpdates", settings.checkUpdates)
    }

    /** What a backup holds, handed on by [read] one part at a time. */
    private interface Parts {
        /** A song of the listener, which playlists and plays name by its id. */
        fun ownSong(song: Track) = Unit

        /** A song of the listener that is saved. */
        fun ownFavorite(id: String) = Unit

        fun settings(values: JSONObject)

        fun playlist(playlist: BackupPlaylist)

        fun plays(entries: List<LibraryStore.PlayEntry>)

        fun ownPlays(entries: List<OwnPlay>) = Unit
    }

    /**
     * Merges a backup into this install. A playlist of the backup adds what the one of its name on
     * the phone lacks, see [PlaylistPlaces]. A backup with a long history is too big to hold, so
     * [open] gives the file twice: the first reading checks all of it and changes nothing, and the
     * second one merges it.
     */
    fun restore(open: () -> InputStream): Summary = app.withCopyOfBackup(open, ::checkAndMerge)

    private fun checkAndMerge(open: () -> InputStream): Summary {
        val names = HashMap<String, Int>()
        val own = HashMap<String, Track>()
        val played = HashMap<String, Long>()
        open().use { input ->
            read(
                input,
                object : Parts {
                    override fun settings(values: JSONObject) {
                        val _ = settingsOf(values, app.settings.state.value)
                    }

                    override fun ownSong(song: Track) {
                        own[song.id] = song
                    }

                    override fun playlist(playlist: BackupPlaylist) {
                        names.merge(playlist.title, 1, Int::plus)
                    }

                    override fun plays(entries: List<LibraryStore.PlayEntry>) = Unit

                    override fun ownPlays(entries: List<OwnPlay>) {
                        entries.forEach { played.putIfAbsent(it.song, it.playedAt) }
                    }
                }
            )
        }
        // No file is stored while the songs of the backup look for theirs, see LocalImporter.
        return synchronized(app.library.filing) {
            val places = PlaylistPlaces(app.library.playlists(), names)
            bringIn(open, places, RestoredFiles(app, own, played))
        }
    }

    /** The second reading of a backup, which brings it into the library. */
    private fun bringIn(
        open: () -> InputStream,
        places: PlaylistPlaces,
        files: RestoredFiles
    ): Summary {
        var settings: JSONObject? = null
        var playlists = 0
        var plays = 0
        open().use { input ->
            read(
                input,
                object : Parts {
                    override fun settings(values: JSONObject) {
                        settings = values
                    }

                    override fun ownFavorite(id: String) {
                        files.find(id)?.let { app.library.setFavorite(it, true) }
                    }

                    override fun playlist(playlist: BackupPlaylist) {
                        playlists++
                        merge(playlist.title, playlist.songs(files), places)
                    }

                    override fun plays(entries: List<LibraryStore.PlayEntry>) {
                        // A file from elsewhere can name a song of the listener among these.
                        plays += app.library.importPlays(
                            entries.map {
                                if (it.track.isFile) it.copy(track = files.of(it.track)) else it
                            }
                        )
                    }

                    override fun ownPlays(entries: List<OwnPlay>) {
                        plays += app.library.importPlays(
                            entries.mapNotNull { play ->
                                files.find(play.song)?.let {
                                    LibraryStore.PlayEntry(it, play.playedAt, play.listenedMs)
                                }
                            }
                        )
                    }
                }
            )
        }
        // Last, so that a restore that stops at a full storage leaves the settings as they were.
        settings?.let(::applySettings)
        return Summary(playlists, plays)
    }

    /** Puts [tracks] into the playlist with [title] that [places] has for it, or into a new one. */
    private fun merge(title: String, tracks: List<Track>, places: PlaylistPlaces) {
        // The playlists of the phone were read at the start, and one can be deleted since.
        val existing = places.take(title, tracks.map(Track::id).toSet())
            ?.takeIf { app.library.hasPlaylist(it.id) }
        // A repair of a damaged library can keep the place of a song and lose the song, which the
        // backup still has.
        val present = existing?.let { app.library.playlistTracks(it.id) }.orEmpty()
            .mapTo(HashSet(), Track::id)
        // A restore that stops, such as at a full storage, leaves no playlist with a part of its
        // songs.
        val _ = app.library.addAllToPlaylist(tracks.filter { it.id !in present }) {
            existing?.takeIf { app.library.hasPlaylist(it.id) }
                ?: app.library.createPlaylist(title)
        }
    }

    /**
     * Reads a backup from [input] and gives its parts to [parts] in the order of the file, the
     * plays in groups of [PLAY_PAGE]. A file that is not a backup, or is damaged, ends in an
     * exception.
     */
    private fun read(input: InputStream, parts: Parts) {
        val source = WatchedInput(input)
        val reader = JsonReader(source.bufferedReader(Charsets.UTF_8))
        val head = JSONObject()
        try {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw BackupException(
                    Problem.BACKUP_INVALID,
                    "This file is not an OpenTune backup."
                )
            }
            reader.beginObject()
            while (reader.hasNext()) {
                when (val name = reader.nextName()) {
                    "settings" -> if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        parts.settings(objectOf(reader))
                    } else {
                        reader.skipValue()
                    }

                    "ownSongs" -> each(reader) { entry ->
                        val song = JsonCodec.decodeBackupTrack(entry)
                        if (song.isFile && BackupBounds.isId(song.id)) parts.ownSong(song)
                    }

                    "ownFavorites" -> each(reader) { parts.ownFavorite(it.getString("song")) }

                    "playlists" -> each(reader) { parts.playlist(playlistOf(it)) }

                    "plays" -> groups(reader, parts::plays, ::playOf)

                    "ownPlays" -> groups(reader, parts::ownPlays) {
                        OwnPlay(
                            it.getString("song"),
                            BackupBounds.playedAt(it.getLong("playedAt")),
                            BackupBounds.listened(it.getLong("listenedMs"))
                        )
                    }

                    "format" -> {
                        head.put(name, valueOf(reader, 0))
                        checkFormat(head)
                    }

                    "version" -> {
                        head.put(name, valueOf(reader, 0))
                        checkVersion(head)
                    }

                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        } catch (damaged: IOException) {
            // The reader refuses text that is no JSON with an IOException of its own, which the
            // file cannot be told apart from by its type.
            throw source.failure ?: JSONException("The backup is damaged: ${damaged.message}")
        } catch (damaged: JSONException) {
            // An entry of the file of another app can fail before the file has said what it is.
            checkFormat(head)
            throw damaged
        }
        checkFormat(head)
        checkVersion(head)
    }

    /** Gives each object of the list at the reader to [take]. What is no list is passed over. */
    private fun each(reader: JsonReader, take: (JSONObject) -> Unit) {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return
        }
        reader.beginArray()
        while (reader.hasNext()) take(objectOf(reader))
        reader.endArray()
    }

    /**
     * The list at the reader, decoded by [decode] and handed to [take] in groups of [PLAY_PAGE].
     * An entry that [decode] has nothing for is left out.
     */
    private fun <T : Any> groups(
        reader: JsonReader,
        take: (List<T>) -> Unit,
        decode: (JSONObject) -> T?
    ) {
        val group = ArrayList<T>(PLAY_PAGE)
        each(reader) { entry ->
            decode(entry)?.let(group::add)
            if (group.size == PLAY_PAGE) {
                take(group.toList())
                group.clear()
            }
        }
        if (group.isNotEmpty()) take(group)
    }

    /** A play of a song of TIDAL, or null when its song has no id that a song can have. */
    private fun playOf(entry: JSONObject): LibraryStore.PlayEntry? {
        val play = LibraryStore.PlayEntry(
            JsonCodec.decodeBackupTrack(entry.getJSONObject("track")),
            BackupBounds.playedAt(entry.getLong("playedAt")),
            BackupBounds.listened(entry.getLong("listenedMs"))
        )
        return play.takeIf { BackupBounds.isId(it.track.id) }
    }

    /** An input that keeps the failure of the file, so that it is told from a damaged text. */
    internal class WatchedInput(input: InputStream) : FilterInputStream(input) {
        var failure: IOException? = null
            private set

        override fun read(): Int = watched { super.read() }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            watched { super.read(buffer, offset, length) }

        private fun watched(read: () -> Int): Int = try {
            read()
        } catch (error: IOException) {
            failure = error
            throw error
        }
    }

    private fun checkFormat(head: JSONObject) {
        if (head.optString("format") != "opentune-backup") {
            throw BackupException(Problem.BACKUP_INVALID, "This file is not an OpenTune backup.")
        }
    }

    private fun checkVersion(head: JSONObject) {
        if (head.optInt("version") !in 1..1) {
            throw BackupException(
                Problem.BACKUP_TOO_NEW,
                "This backup comes from a newer version of OpenTune."
            )
        }
    }

    private fun objectOf(reader: JsonReader): JSONObject = valueOf(reader, 0) as? JSONObject
        ?: throw JSONException("An entry of the backup is no object.")

    /**
     * The value at the reader as org.json holds it, which is what the decoders of the app read. A
     * file that nests deeper than any backup does is refused before it can exhaust the stack.
     */
    private fun valueOf(reader: JsonReader, depth: Int): Any {
        if (depth > MAX_DEPTH) throw JSONException("The backup nests too deeply.")
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().also {
                reader.beginObject()
                while (reader.hasNext()) it.put(reader.nextName(), valueOf(reader, depth + 1))
                reader.endObject()
            }

            JsonToken.BEGIN_ARRAY -> JSONArray().also {
                reader.beginArray()
                while (reader.hasNext()) it.put(valueOf(reader, depth + 1))
                reader.endArray()
            }

            JsonToken.STRING -> reader.nextString()

            JsonToken.NUMBER -> JSONTokener(reader.nextString()).nextValue()

            JsonToken.BOOLEAN -> reader.nextBoolean()

            else -> {
                reader.nextNull()
                JSONObject.NULL
            }
        }
    }

    /** The name and the songs of a playlist of a backup. */
    private fun playlistOf(entry: JSONObject): BackupPlaylist {
        // The library keeps a name without the spaces around it, and as a text that is whole.
        val title = BackupBounds.text(entry.getString("title").trim().wellFormed())
        if (title.isEmpty()) {
            throw BackupException(Problem.BACKUP_INVALID, "A playlist of this backup has no name.")
        }
        val tracks = entry.optJSONArray("tracks") ?: JSONArray()
        val own = entry.optJSONArray("ownSongs") ?: JSONArray()
        return BackupPlaylist(
            title,
            (0 until tracks.length())
                .map { JsonCodec.decodeBackupTrack(tracks.getJSONObject(it)) }
                .filter { BackupBounds.isId(it.id) },
            (0 until own.length()).map { own.getJSONObject(it) }
                .map { BackupPlaylist.Place(it.getInt("at"), it.getString("song")) }
        )
    }

    /**
     * The server that a backup names, which has to pass the check of the settings. A text that is
     * no address is not taken, and the server of [current] stays.
     */
    private fun scrobbleServer(values: JSONObject, current: Settings): ScrobbleServer.Restored {
        val server = ScrobbleServer.restored(
            current.scrobbleServer,
            values.optString("scrobbleServer", current.scrobbleServer)
        )
        if (server.refused) {
            app.debugLog.add(
                DebugLog.Category.SET,
                "backup scrobbleServer is no server address, keeping the present one"
            )
        }
        return server
    }

    /**
     * Applies the settings of a backup. A token is entered for one server, so a restore that moves
     * scrobbling to another server removes the token first. The token then never meets the new
     * server, which can be one that another person put into the file, and scrobbling stays off
     * until the listener enters a token for the new server. A backup holds no token, so on a phone
     * without one scrobbling stays off too.
     */
    private fun applySettings(values: JSONObject) {
        val present = app.settings.state.value
        val moved = scrobbleServer(values, present).changed
        // A token that cannot be read at the moment goes as well.
        if (moved && app.sessions.storesScrobbleToken) app.sessions.setScrobbleToken("")
        // A login that waits is switched on by its listener only.
        val off = app.sessions.loginHeld || !app.sessions.storesScrobbleToken
        app.settings.update {
            settingsOf(values, it).let { restored ->
                if (off) restored.copy(scrobble = false) else restored
            }
        }
    }

    /** The settings of a backup. What it does not name stays as it is in [current]. */
    private fun settingsOf(values: JSONObject, current: Settings): Settings {
        fun quality(name: String, fallback: AudioQuality) =
            runCatching { AudioQuality.valueOf(values.getString(name)) }
                .onFailure {
                    app.debugLog.add(
                        DebugLog.Category.SET,
                        "backup $name unknown, keeping ${fallback.name}: ${DebugLog.describe(
                            it,
                            messages = false
                        )}"
                    )
                }.getOrDefault(fallback)
        val server = scrobbleServer(values, current)
        return current.copy(
            quality = quality("quality", current.quality),
            mobileQuality = quality("mobileQuality", current.mobileQuality),
            downloadOnWifi = values.optBoolean("downloadOnWifi", current.downloadOnWifi),
            theme = io.github.yyan115.opentune.ui.migrateTheme(
                values.optString("theme", current.theme),
                values.optString("colorTheme").ifBlank { null }
            ),
            normalization = values.optString("normalization", current.normalization),
            equalizer = values.optBoolean("equalizer", current.equalizer),
            equalizerLevels = values.optJSONArray("equalizerLevels")?.let { array ->
                (0 until array.length()).map(array::getInt)
            }
                ?: current.equalizerLevels,
            bitPerfect = values.optBoolean("bitPerfect", current.bitPerfect),
            allowAiContent = values.optBoolean("allowAiContent", current.allowAiContent),
            downloadSaved = values.optBoolean(
                "downloadSaved",
                values.optBoolean("keepFavoritesOffline", current.downloadSaved)
            ),
            downloadPlayed = values.optBoolean("downloadPlayed", current.downloadPlayed),
            scrobble = values.optBoolean("scrobble", current.scrobble),
            scrobbleServer = server.server,
            // A backup of an earlier version has none of the settings below, and the present values
            // stay.
            equalizerCustom = values.optJSONArray("equalizerCustom")?.let { array ->
                (0 until array.length()).map(array::getInt)
            }
                ?: current.equalizerCustom,
            equalizerUsesCustom = values.optBoolean(
                "equalizerUsesCustom",
                current.equalizerUsesCustom
            ),
            autoplay = values.optBoolean("autoplay", current.autoplay),
            // A backup of an earlier version holds the window in hours.
            avoidRepeatMinutes = (
                if (values.has("avoidRepeatMinutes")) {
                    values.optInt("avoidRepeatMinutes")
                } else if (values.has("avoidRepeatHours")) {
                    RepeatWindow.fromHours(values.optInt("avoidRepeatHours"))
                } else {
                    current.avoidRepeatMinutes
                }
                ).coerceIn(0, RepeatWindow.MAX_MINUTES),
            visualizer = values.optBoolean("visualizer", current.visualizer),
            checkUpdates = values.optBoolean("checkUpdates", current.checkUpdates)
        )
    }
}
