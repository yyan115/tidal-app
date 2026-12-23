package io.github.yyan115.opentune.data

import android.content.Context
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.PartInfo
import io.github.yyan115.opentune.playback.AudioSources
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/**
 * What an interrupted download keeps for its next try, so that it goes on where it stopped: the
 * part of the file that arrived for a song that TIDAL sends as one file, or the segments and the
 * stream description for a song that TIDAL sends in segments. It also keeps the percentage, so that
 * the queue shows it while the download waits for its next try. A cancelled or failed download
 * leaves nothing behind.
 */
@UnstableApi
class PartialDownload(private val app: OpenTuneApp, private val trackId: String) {
    private val directory = File(app.filesDir, "downloads").apply { mkdirs() }
    private val name = AudioSources.safeId(trackId)

    /** The part of a file that arrived. */
    val part = File(directory, "$name.part")

    /** What the part belongs to: the quality that TIDAL sent and the length of the whole file. */
    private val partInfo = File(directory, "$name.part.json")

    /** The new description, under its own name until it is whole. */
    private val next = File(directory, "$name.part.json.new")

    /**
     * What [part] belongs to, or null when no part is kept or its description cannot be read. A
     * part without a description starts over.
     */
    fun partOf(): PartInfo? {
        if (!part.exists() || !partInfo.exists()) return null
        return app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "description of a part") {
            val json = JSONObject(partInfo.readText())
            PartInfo(json.getString("quality"), json.optLong("length", -1))
        }
    }

    // The new description replaces the old one in one step, after it reached the storage, so that
    // a stop during the write keeps the old one.
    fun describePart(info: PartInfo) {
        FileOutputStream(next).use { output ->
            output.write(
                JSONObject().put("quality", info.quality).put("length", info.length).toString()
                    .toByteArray()
            )
            output.fd.sync()
        }
        try {
            Files.move(
                next.toPath(),
                partInfo.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (error: IOException) {
            val _ = next.delete()
            throw error
        }
    }

    fun dropPart() {
        // A song that TIDAL sends in segments has none of them.
        val _ = part.delete()
        val _ = partInfo.delete()
        val _ = next.delete()
    }

    /**
     * Whether the segments of an earlier try for [requested] quality are kept, with the description
     * of their stream.
     */
    fun hasSegments(requested: String): Boolean = app.sources.offlineFile(trackId).exists() &&
        app.sources.requestedQuality(trackId) == requested

    /** Removes the segments of an earlier try and the description of their stream. */
    fun dropSegments() {
        val _ = app.sources.unfinishedOfflineFile(trackId).delete()
        if (app.sources.offlineFile(trackId).exists()) app.sources.removeOffline(trackId)
    }

    /** Removes everything that a try kept, and its percentage. */
    fun drop() {
        dropPart()
        dropSegments()
        forgetProgress(app, trackId)
    }

    companion object {
        private fun store(context: Context) =
            context.getSharedPreferences("download_progress", Context.MODE_PRIVATE)

        /** The percentage that a download reached before it stopped, or 0. */
        fun progress(context: Context, trackId: String): Int = store(context).getInt(trackId, 0)

        fun keepProgress(context: Context, trackId: String, percent: Int) =
            store(context).edit().putInt(trackId, percent).apply()

        /** The songs whose download kept something for its next try. */
        fun kept(context: Context): Set<String> = store(context).all.keys.toSet()

        fun forgetProgress(context: Context, trackId: String) =
            store(context).edit().remove(trackId).apply()
    }
}
