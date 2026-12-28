package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.exoplayer.dash.DashSegmentIndex
import androidx.media3.exoplayer.dash.manifest.DashManifest
import io.github.yyan115.opentune.core.OutsideJson
import java.io.File
import java.util.Base64
import org.json.JSONObject

/** The start of an address that holds the manifest of a stream. */
internal const val MANIFEST_ADDRESS = "data:application/dash+xml;base64,"

/** The address that holds the manifest itself. */
internal fun manifestAddress(manifest: String): String =
    MANIFEST_ADDRESS + Base64.getEncoder().encodeToString(manifest.toByteArray(Charsets.UTF_8))

/**
 * What the player needs to play a stream again: its address, what TIDAL said of its sound and the
 * gains of the song.
 */
@UnstableApi
internal data class StreamRecord(
    val address: String,
    val mimeType: String?,
    val quality: String?,
    val gains: AudioSources.Gains?
)

/**
 * The records of the streams whose address the player has forgotten, one file in [folder] for each
 * song, of the [limit] songs that were written last. A record is small and is written as it is: a
 * compressor keeps native memory with every thread that used it, which adds up over a long queue.
 */
@UnstableApi
internal class StreamRecords(private val folder: () -> File, private val limit: Int = LAST) {
    fun keep(id: String, record: StreamRecord) {
        val held = folder().apply { mkdirs() }
        val file = held.resolve(AudioSources.safeId(id))
        file.writeText(write(record))
        val others = held.listFiles().orEmpty().filter { it != file }
        if (others.size >= limit) {
            others.sortedBy(File::lastModified).take(others.size + 1 - limit)
                .forEach { val _ = it.delete() }
        }
    }

    /** The record of the song [id], or null for a song that has none. */
    fun find(id: String): StreamRecord? {
        val file = folder().resolve(AudioSources.safeId(id))
        if (!file.exists()) return null
        return read(file.readText())
    }

    fun clear() {
        val held = folder()
        check(held.deleteRecursively()) { "The records of the streams could not be removed." }
    }

    private fun write(record: StreamRecord): String = JSONObject().apply {
        if (record.address.startsWith(MANIFEST_ADDRESS)) {
            val encoded = record.address.removePrefix(MANIFEST_ADDRESS)
            put("manifest", Base64.getDecoder().decode(encoded).toString(UTF_8))
        } else {
            put("uri", record.address)
        }
        record.mimeType?.let { put("mime", it) }
        record.quality?.let { put("quality", it) }
        record.gains?.let { gains ->
            put(
                "gains",
                JSONObject().apply {
                    gains.track?.let { put("track", it) }
                    gains.trackPeak?.let { put("trackPeak", it) }
                    gains.album?.let { put("album", it) }
                    gains.albumPeak?.let { put("albumPeak", it) }
                }
            )
        }
    }.toString()

    private fun read(text: String): StreamRecord {
        val json = OutsideJson.jsonObject(text)
        val gains = json.optJSONObject("gains")?.let { found ->
            fun number(name: String) = found.optDouble(name, Double.NaN).takeIf { !it.isNaN() }
            AudioSources.Gains(
                number("track"),
                number("trackPeak"),
                number("album"),
                number("albumPeak")
            )
        }
        val address = if (json.has("manifest")) {
            manifestAddress(json.getString("manifest"))
        } else {
            json.getString("uri")
        }
        return StreamRecord(
            address,
            json.optString("mime").takeIf(String::isNotEmpty),
            json.optString("quality").takeIf(String::isNotEmpty),
            gains
        )
    }

    private companion object {
        /** Far more songs than the cache of the streams holds, in the lowest quality too. */
        const val LAST = 1000
        val UTF_8 = Charsets.UTF_8
    }
}

/** Whether every byte of the file at [address] is in this cache. */
@UnstableApi
internal fun Cache.holds(address: String): Boolean {
    val length = ContentMetadata.getContentLength(getContentMetadata(address))
    return length != C.LENGTH_UNSET.toLong() && isCached(address, 0, length)
}

/** The address of every file of the stream, or null for a manifest that does not name them all. */
@UnstableApi
internal fun DashManifest.fileAddresses(): List<String>? {
    val found = mutableListOf<String>()
    for (number in 0 until periodCount) {
        val length = getPeriodDurationUs(number)
        for (representation in getPeriod(number).adaptationSets.flatMap { it.representations }) {
            val index = representation.index ?: return null
            val count = index.getSegmentCount(length)
            if (count == DashSegmentIndex.INDEX_UNBOUNDED.toLong()) return null
            val segments = (0 until count).map { index.getSegmentUrl(index.firstSegmentNum + it) }
            val base = representation.baseUrls.first().url
            val ahead = listOfNotNull(representation.initializationUri, representation.indexUri)
            (ahead + segments).forEach { found += it.resolveUriString(base) }
        }
    }
    return found
}
