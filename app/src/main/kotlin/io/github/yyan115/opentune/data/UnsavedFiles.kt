package io.github.yyan115.opentune.data

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The files of downloads that are not saved in the library yet. A file is noted as soon as its
 * address is known, and it leaves the note when its song is saved. If the app is stopped between
 * the two, the file has no song and no record, and a scan of the music folder would list it as a
 * song of its own. The note, kept on the device, names it, so that the next start removes it and
 * removes nothing else. A file that this run of the app writes or saves is never removed.
 */
@UnstableApi
class UnsavedFiles(private val app: OpenTuneApp) {
    /** The file at [uri], written for the song with [trackId]. */
    data class Entry(val trackId: String, val uri: String)

    private val file = File(app.filesDir, "unsaved-download-files.txt")

    // The notes of this run of the app that wait for their song. A note of an earlier run is a
    // leftover.
    private val busy = mutableSetOf<Entry>()

    @Synchronized
    fun entries(): List<Entry> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            line.split(SEPARATOR, limit = 2).takeIf { it.size == 2 }?.let { Entry(it[0], it[1]) }
        }
    }

    @Synchronized
    fun add(entry: Entry) {
        write((entries() - entry + entry).takeLast(LIMIT))
        busy += entry
    }

    @Synchronized
    private fun remove(entry: Entry) {
        // The file is nobody's from here on. A note that cannot be written stays as a leftover.
        busy -= entry
        val noted = entries()
        if (entry in noted) write(noted - entry)
    }

    @Synchronized
    private fun leftover(entry: Entry) = entry !in busy

    // The new note replaces the old one in one step, so that a stop during the write keeps the old
    // one.
    private fun write(list: List<Entry>) {
        val next = File(file.path + ".new")
        next.writeText(list.joinToString("") { "${it.trackId}$SEPARATOR${it.uri}\n" })
        try {
            Files.move(
                next.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (error: IOException) {
            val _ = next.delete()
            throw error
        }
    }

    /** Takes the note away once the song with the file is saved. */
    fun saved(entry: Entry) {
        try {
            remove(entry)
        } catch (error: IOException) {
            // The next start finds the song with the file and drops the note.
            app.debugLog.fault(
                Fault.FILE_DELETE_FAILED,
                "note of a saved download file",
                error,
                DebugLog.Song(entry.trackId, "")
            )
        }
    }

    /**
     * Removes a file that was not saved, and its note. A failure keeps the note, so that the next
     * run tries again, and so does a memory card that is away.
     */
    fun discard(entry: Entry) {
        synchronized(this) { busy -= entry }
        try {
            val file = Uri.parse(entry.uri)
            val gone = app.downloadFiles.gone
            if (!app.downloadFiles.delete(file, missing = { !gone.isAway(file) }) &&
                !gone.wentWithItsFolder(file)
            ) {
                throw IOException("Android does not let the app remove the file.")
            }
            remove(entry)
        } catch (error: Exception) {
            app.debugLog.fault(
                Fault.FILE_DELETE_FAILED,
                "unsaved download file",
                error,
                DebugLog.Song(entry.trackId, "")
            )
        }
    }

    /**
     * Removes the files of the notes of an earlier run of the app whose song was not saved with
     * them. The note of a file that its song holds goes, and the file stays.
     */
    fun removeUnsaved() {
        for (entry in entries().filter(::leftover)) {
            if (app.library.get(entry.trackId)?.localUri == entry.uri) {
                remove(entry)
            } else {
                discard(entry)
            }
        }
    }

    private companion object {
        const val SEPARATOR = '\t'

        /** A note holds one file at a time in practice, so this bounds a note that grew. */
        const val LIMIT = 100
    }
}
