package io.github.yyan115.opentune.data

import android.util.JsonReader
import android.util.JsonToken
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.BackupBounds
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ScrobbleServer
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.wellFormed
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** A backup file that cannot be restored. [problem] tells the app which sentence to show. */
class BackupException(val problem: Problem, message: String) : IllegalArgumentException(message)

/**
 * Saves and restores what lives only on the device: settings, device playlists and listening
 * history. TIDAL data stays in the account, and account tokens, downloads and imported files are
 * never included.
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
        writer.write(""""settings":${settingsJson(settings)},"playlists":[""")
        app.library.playlists().forEachIndexed { index, playlist ->
            if (index > 0) writer.write(",")
            // Imported files cannot be restored on another install, so only TIDAL tracks are kept.
            val tracks = app.library.playlistTracks(playlist.id).filterNot { it.isFile }
            writer.write(
                JSONObject().put("title", playlist.title)
                    .put("tracks", JSONArray(tracks.map(JsonCodec::encodeBackupTrack)))
                    .toString().wellFormed()
            )
        }
        writer.write("],\"plays\":[")
        var first = true
        var page = app.library.playsAfter(0, PLAY_PAGE)
        while (page.rows > 0) {
            for (play in page.plays.filterNot { it.track.isFile }) {
                writer.write(if (first) "\n" else ",\n")
                first = false
                writer.write(
                    JSONObject().put("track", JsonCodec.encodeBackupTrack(play.track))
                        .put(
                            "playedAt",
                            play.playedAt
                        ).put("listenedMs", play.listenedMs).toString().wellFormed()
                )
            }
            page = app.library.playsAfter(page.last, PLAY_PAGE)
        }
        writer.write("\n]}\n")
        writer.flush()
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
        fun settings(values: JSONObject)

        fun playlist(title: String, tracks: List<Track>)

        fun plays(entries: List<LibraryStore.PlayEntry>)
    }

    /**
     * Merges a backup into this install. A playlist of the backup adds what the one of its name on
     * the phone lacks, see [PlaylistPlaces]. A backup with a long history is too big to hold, so
     * [open] gives the file twice: the first reading checks all of it and changes nothing, and the
     * second one merges it.
     */
    fun restore(open: () -> InputStream): Summary {
        val names = HashMap<String, Int>()
        open().use { input ->
            read(
                input,
                object : Parts {
                    override fun settings(values: JSONObject) {
                        val _ = settingsOf(values, app.settings.state.value)
                    }

                    override fun playlist(title: String, tracks: List<Track>) {
                        names.merge(title, 1, Int::plus)
                    }

                    override fun plays(entries: List<LibraryStore.PlayEntry>) = Unit
                }
            )
        }
        val places = PlaylistPlaces(app.library.playlists(), names)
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

                    override fun playlist(title: String, tracks: List<Track>) {
                        playlists++
                        val existing = places.take(title, tracks.map(Track::id).toSet())
                        val playlist = existing ?: app.library.createPlaylist(title)
                        val present = existing?.trackIds.orEmpty().toSet()
                        tracks.filter { it.id !in present }.forEach {
                            app.library.addToPlaylist(playlist.id, it)
                        }
                    }

                    override fun plays(entries: List<LibraryStore.PlayEntry>) {
                        plays += app.library.importPlays(entries)
                    }
                }
            )
        }
        // Last, so that a restore that stops at a full storage leaves the settings as they were.
        settings?.let(::applySettings)
        return Summary(playlists, plays)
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

                    "playlists" -> if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            val (title, tracks) = playlistOf(objectOf(reader))
                            parts.playlist(title, tracks)
                        }
                        reader.endArray()
                    } else {
                        reader.skipValue()
                    }

                    "plays" -> if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        reader.beginArray()
                        val group = ArrayList<LibraryStore.PlayEntry>(PLAY_PAGE)
                        while (reader.hasNext()) {
                            playOf(objectOf(reader))?.let { group += it }
                            if (group.size == PLAY_PAGE) {
                                parts.plays(group.toList())
                                group.clear()
                            }
                        }
                        reader.endArray()
                        if (group.isNotEmpty()) parts.plays(group)
                    } else {
                        reader.skipValue()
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
        }
        checkFormat(head)
        checkVersion(head)
    }

    /** An input that keeps the failure of the file, so that it is told from a damaged text. */
    private class WatchedInput(input: InputStream) : FilterInputStream(input) {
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

    /** A play of a backup, or null when its song has no id, because nothing can open that one. */
    private fun playOf(entry: JSONObject): LibraryStore.PlayEntry? = LibraryStore.PlayEntry(
        JsonCodec.decodeBackupTrack(entry.getJSONObject("track")),
        BackupBounds.playedAt(entry.getLong("playedAt")),
        BackupBounds.listened(entry.getLong("listenedMs"))
    ).takeIf { BackupBounds.isId(it.track.id) }

    /** The name and the songs of a playlist of a backup. */
    private fun playlistOf(entry: JSONObject): Pair<String, List<Track>> {
        // The library keeps a name without the spaces around it, and as a text that is whole.
        val title = BackupBounds.text(entry.getString("title").trim().wellFormed())
        if (title.isEmpty()) {
            throw BackupException(Problem.BACKUP_INVALID, "A playlist of this backup has no name.")
        }
        val tracks = entry.optJSONArray("tracks") ?: return title to emptyList()
        return title to (0 until tracks.length())
            .map { JsonCodec.decodeBackupTrack(tracks.getJSONObject(it)) }
            .filter { BackupBounds.isId(it.id) }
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
     * until the listener enters a token for the new server.
     */
    private fun applySettings(values: JSONObject) {
        val present = app.settings.state.value
        val moved = scrobbleServer(values, present).changed
        val tokenRemoved = moved && app.sessions.scrobbleToken() != null
        if (tokenRemoved) app.sessions.setScrobbleToken("")
        // A login that waits is switched on by its listener only.
        val off = tokenRemoved || app.sessions.loginHeld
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
