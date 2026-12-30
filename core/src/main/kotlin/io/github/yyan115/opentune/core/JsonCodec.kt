package io.github.yyan115.opentune.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The text with each half of a sign, such as the first half of an emoji that a service cut,
 * replaced by the sign for an unreadable one. The database of Android joins such a half with the
 * sign after it. In a stored entry that is the closing quote, and the entry can then not be read
 * any more.
 */
fun String.wellFormed(): String {
    // A loop over the places of the text takes less time than the iterator of a text, which counts
    // for the text of a queue of thousands of songs.
    var first = 0
    while (first < length && !this[first].isSurrogate()) first++
    if (first == length) return this
    return buildString(length) {
        var index = 0
        while (index < this@wellFormed.length) {
            val sign = this@wellFormed[index++]
            if (sign.isHighSurrogate() && index < this@wellFormed.length &&
                this@wellFormed[index].isLowSurrogate()
            ) {
                append(sign).append(this@wellFormed[index++])
            } else {
                append(if (sign.isSurrogate()) UNREADABLE else sign)
            }
        }
    }
}

private val UNREADABLE = Char(0xFFFD)

/** The year at the start of a release date. */
private const val YEAR_SIGNS = 4

object JsonCodec {
    fun track(value: JSONObject): Track {
        val album = value.optJSONObject("album")
        val artists = value.optJSONArray("artists")
        val artist = if (artists != null && artists.length() > 0) {
            (0 until artists.length()).map { text(artists.optJSONObject(it), "name") }
                .filter(String::isNotBlank).distinct().joinToString(", ")
        } else {
            text(value.optJSONObject("artist"), "name")
        }
        val primary = artists?.optJSONObject(0) ?: value.optJSONObject("artist")
        return Track(
            id = value.get("id").toString(),
            title = text(value, "title").ifBlank { Placeholders.untitled }.let { title ->
                val version = text(value, "version").takeIf(String::isNotBlank)
                if (version != null && !title.contains(version, ignoreCase = true)) {
                    "$title ($version)"
                } else {
                    title
                }
            },
            artist = artist.ifBlank {
                text(value, "artistName").ifBlank { Placeholders.unknownArtist }
            },
            album = text(album, "title"),
            albumId = album?.opt("id")?.toString().orEmpty(),
            artwork = image(album?.optString("cover") ?: value.optString("cover")),
            durationMs = value.optLong("duration") * 1000,
            explicit = value.optBoolean("explicit"),
            artistId = primary?.opt("id")?.toString()?.takeIf { it != "null" }.orEmpty(),
            trackNumber = value.optInt("trackNumber"),
            discNumber = value.optInt("volumeNumber"),
            replayGain = number(value, "replayGain"),
            peak = number(value, "peak"),
            tags = tags(value),
            ai = value.optBoolean("ai")
        )
    }

    /** Quality and format badges such as HIRES_LOSSLESS or DOLBY_ATMOS. */
    fun tags(value: JSONObject): List<String> {
        val result = linkedSetOf<String>()
        val tagArray = value.optJSONObject("mediaMetadata")?.optJSONArray("tags")
        if (tagArray != null) {
            for (index in 0 until tagArray.length()) {
                tagArray.optString(index).takeIf(String::isNotBlank)?.let(result::add)
            }
        }
        val modes = value.optJSONArray("audioModes")
        if (modes != null) {
            for (index in 0 until modes.length()) {
                if (modes.optString(index) == "DOLBY_ATMOS") {
                    result.add("DOLBY_ATMOS")
                }
            }
        }
        return result.toList()
    }

    private fun number(value: JSONObject, name: String): Double? = if (value.has(name) &&
        !value.isNull(name)
    ) {
        value.optDouble(name, Double.NaN).takeIf { !it.isNaN() }
    } else {
        null
    }

    /**
     * A string field, or an empty string when the field is missing or JSON null (which org.json
     * would turn into the text "null").
     */
    private fun text(value: JSONObject?, name: String): String = if (value == null ||
        value.isNull(name)
    ) {
        ""
    } else {
        value.optString(name)
    }

    fun release(value: JSONObject, type: ReleaseType): Release {
        val artists = value.optJSONArray("artists")
        val firstArtist = artists?.optJSONObject(0) ?: value.optJSONObject("artist")
        val artistName = text(value.optJSONObject("artist"), "name").takeIf(String::isNotBlank)
            ?: artists?.let { list ->
                (0 until list.length()).mapNotNull {
                    text(list.optJSONObject(it), "name")
                }.filter(String::isNotBlank).distinct().joinToString(", ")
            }?.takeIf(String::isNotBlank)
            ?: text(value.optJSONObject("creator"), "name")
        val mixImage = value.optJSONObject("images")?.let { images ->
            (
                images.optJSONObject("MEDIUM") ?: images.optJSONObject("LARGE")
                    ?: images.optJSONObject("SMALL")
                )?.optString("url")
        }
        val artwork = when (type) {
            ReleaseType.VIDEO -> value.optString("imageId").takeIf {
                it.isNotBlank() && it != "null"
            }?.let { image(it, "640x360") }

            ReleaseType.MIX -> mixImage?.takeIf(String::isNotBlank)

            // Artist pictures exist at 750x750, not at the 640x640 used for album covers.
            ReleaseType.ARTIST -> image(
                value.optString("picture").takeIf { it != "null" },
                "750x750"
            )
                ?: image(value.optString("selectedAlbumCoverFallback").takeIf { it != "null" })

            else -> image(
                value.optString("cover").takeIf { it != "null" }.orEmpty().ifBlank {
                    value.optString("squareImage").takeIf { it != "null" }.orEmpty().ifBlank {
                        value.optString("image").takeIf { it != "null" }.orEmpty().ifBlank {
                            value.optString("picture").takeIf { it != "null" }.orEmpty().ifBlank {
                                value.optString("selectedAlbumCoverFallback").takeIf {
                                    it != "null"
                                }.orEmpty()
                            }
                        }
                    }
                }
            )
        }
        val subtitle = when (type) {
            // The short subtitle of a mix is "Created by TIDAL" for every mix. The subtitle names
            // its artists, as TIDAL's app shows them.
            ReleaseType.MIX -> text(value, "subTitle").ifBlank { text(value, "shortSubtitle") }

            ReleaseType.VIDEO -> formatDuration(value.optLong("duration") * 1000)

            else -> text(value, "releaseDate").takeWholeSigns(YEAR_SIGNS)
        }
        return Release(
            id = (value.opt("uuid") ?: value.opt("id") ?: "").toString(),
            title = text(value, "title").ifBlank {
                text(value, "name").ifBlank { Placeholders.untitled }
            },
            artist = artistName,
            artwork = artwork,
            subtitle = subtitle,
            type = type,
            ownerId = value.optJSONObject("creator")?.let {
                (it.opt("id") ?: it.opt("userId") ?: "").toString()
            }.orEmpty(),
            tags = tags(value),
            description = text(value, "description"),
            artistId = firstArtist?.opt("id")?.toString()?.takeIf { it != "null" }.orEmpty(),
            ai = type == ReleaseType.ALBUM && value.optBoolean("ai"),
            explicit = type == ReleaseType.ALBUM && value.optBoolean("explicit")
        )
    }

    /**
     * Entries of a playlist folder listing: folders and playlists, in the order TIDAL sent them.
     */
    fun folderEntries(value: JSONObject): List<Release> {
        val array = value.optJSONArray("items") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            val data = entry.optJSONObject("data") ?: return@mapNotNull null
            when (entry.optString("itemType")) {
                "FOLDER" -> Release(
                    data.optString("id").ifBlank { entry.optString("trn").substringAfterLast(':') },
                    entry.optString("name").ifBlank { data.optString("name") },
                    "",
                    subtitle = data.optInt("totalNumberOfItems").toString(),
                    type = ReleaseType.FOLDER
                ).takeIf { it.id.isNotBlank() }

                "PLAYLIST" -> release(data, ReleaseType.PLAYLIST).takeIf { it.id.isNotBlank() }

                else -> null
            }
        }
    }

    fun items(value: JSONObject): List<JSONObject> = entries(value).map { it.second }

    /**
     * The entries of a list with their items. An entry such as a saved track holds its item and
     * facts about it, such as when it was saved.
     */
    fun entries(value: JSONObject): List<Pair<JSONObject, JSONObject>> {
        val array = value.optJSONArray("items") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { it to (it.optJSONObject("item") ?: it) }
        }
    }

    /**
     * A time of TIDAL, such as 2020-01-02T03:04:05.678+0000, in milliseconds. A time that cannot be
     * read is 0, which is no time.
     */
    fun time(text: String): Long {
        if (text.isBlank()) return 0
        val normalized = text.replace(Regex("""([+-]\d{2})(\d{2})$"""), "$1:$2")
        return listOf<(String) -> Long>(
            { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() },
            { java.time.LocalDateTime.parse(it).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
        ).firstNotNullOfOrNull { parse ->
            try {
                parse(normalized)
            } catch (unreadable: java.time.DateTimeException) {
                //noinspection SilentCatch: a time in another form is read by the next form, and a time in none is 0, which the list shows without a month
                null
            } catch (outOfRange: ArithmeticException) {
                //noinspection SilentCatch: a year that the milliseconds of a long cannot hold is no time, and the list shows 0 without a month
                null
            }
        } ?: 0
    }

    fun image(id: String?, size: String = "640x640"): String? = id?.takeIf {
        it.isNotBlank() && it != "null"
    }?.let {
        if (it.startsWith("https://")) {
            it
        } else {
            "https://resources.tidal.com/images/${it.replace('-', '/')}/$size.jpg"
        }
    }

    fun encodeTrack(track: Track) = JSONObject().apply {
        put("id", track.id)
        put("title", track.title)
        put("artist", track.artist)
        put("album", track.album)
        put("albumId", track.albumId)
        put("artwork", track.artwork)
        put("durationMs", track.durationMs)
        put("explicit", track.explicit)
        put("localUri", track.localUri)
        put("quality", track.quality)
        put("addedAt", track.addedAt)
        put("artistId", track.artistId)
        put("trackNumber", track.trackNumber)
        if (track.discNumber > 0) put("discNumber", track.discNumber)
        if (track.albumArtist.isNotEmpty()) put("albumArtist", track.albumArtist)
        track.replayGain?.let { put("replayGain", it) }
        track.peak?.let { put("peak", it) }
        if (track.tags.isNotEmpty()) put("tags", JSONArray(track.tags))
        if (track.ai) put("ai", true)
        if (track.fileName.isNotEmpty()) put("fileName", track.fileName)
        if (track.fileSize > 0) put("fileSize", track.fileSize)
    }

    fun decodeTrack(value: JSONObject) = Track(
        id = value.getString("id"),
        title = value.getString("title"), artist = value.getString("artist"),
        album = value.optString("album"), albumId = value.optString("albumId"),
        artwork = value.optString("artwork").takeIf { it.isNotBlank() && it != "null" },
        durationMs = value.optLong("durationMs"), explicit = value.optBoolean("explicit"),
        localUri = value.optString("localUri").takeIf { it.isNotBlank() && it != "null" },
        quality = value.optString("quality").takeIf { it.isNotBlank() && it != "null" },
        addedAt = value.optLong("addedAt"),
        artistId = value.optString("artistId").takeIf { it != "null" }.orEmpty(),
        trackNumber = value.optInt("trackNumber"),
        discNumber = value.optInt("discNumber"), albumArtist = value.optString("albumArtist"),
        replayGain = number(value, "replayGain"), peak = number(value, "peak"),
        tags = value.optJSONArray("tags")?.let { array ->
            (0 until array.length()).map(array::getString)
        }.orEmpty(),
        ai = value.optBoolean("ai"),
        fileName = value.optString("fileName"),
        fileSize = value.optLong("fileSize")
    )

    /**
     * [track] as a backup keeps it. The address of the downloaded file and its quality belong to
     * this device alone, so they are left out.
     */
    fun encodeBackupTrack(track: Track) = encodeTrack(track.copy(localUri = null, quality = null))

    /**
     * A track of a backup. A backup of an earlier version holds the address of a file of the phone
     * that made it, and that address means nothing here, so it is dropped. Its texts are held to
     * their size, see [BackupBounds].
     */
    fun decodeBackupTrack(value: JSONObject) =
        BackupBounds.track(decodeTrack(value).copy(localUri = null, quality = null))

    /** [track] as the text that the device stores. */
    fun storeTrack(track: Track): String = encodeTrack(track).toString().wellFormed()

    fun encodeTracks(tracks: List<Track>) = JSONArray().apply {
        tracks.forEach { put(encodeTrack(it)) }
    }.toString().wellFormed()
    fun decodeTracks(value: String): List<Track> = JSONArray(value).let { array ->
        (0 until array.length()).map { decodeTrack(array.getJSONObject(it)) }
    }

    fun encodeRelease(release: Release) = JSONObject().apply {
        put("id", release.id)
        put("title", release.title)
        put("artist", release.artist)
        put("artwork", release.artwork)
        put("subtitle", release.subtitle)
        put("type", release.type.name)
        put("ownerId", release.ownerId)
        put("artistId", release.artistId)
        put("description", release.description)
        if (release.tags.isNotEmpty()) put("tags", JSONArray(release.tags))
        if (release.ai) put("ai", true)
        if (release.explicit) put("explicit", true)
    }

    fun decodeRelease(json: JSONObject) = Release(
        json.getString("id"), json.getString("title"), json.getString("artist"),
        json.optString("artwork").takeIf { it.isNotBlank() && it != "null" },
        json.optString("subtitle"),
        json.getString("type").let { name ->
            ReleaseType.entries.firstOrNull { it.name == name }
                ?: throw JSONException("Unknown release type")
        },
        json.optString("ownerId"),
        json.optJSONArray("tags")?.let { array ->
            (0 until array.length()).map(array::getString)
        }.orEmpty(),
        json.optString("description"),
        json.optString("artistId"), json.optBoolean("ai"), json.optBoolean("explicit")
    )

    fun encodeReleases(releases: List<Release>) = JSONArray().apply {
        releases.forEach { put(encodeRelease(it)) }
    }.toString().wellFormed()

    fun decodeReleases(value: String): List<Release> = JSONArray(value).let { array ->
        (0 until array.length()).map { decodeRelease(array.getJSONObject(it)) }
    }
}
