package io.github.yyan115.opentune.data

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import java.io.File

/**
 * The name and the size of the files of the songs of the listener, which a backup needs. A song
 * that an earlier version read holds neither, so they are asked for once.
 */
@UnstableApi
class FileFacts(private val app: OpenTuneApp) {
    private val known = HashMap<String, Track>()

    /** [song] with the name and the size of its file, as far as anything knows them. */
    fun of(song: Track): Track = known.getOrPut(song.id) { read(song) }

    private fun read(song: Track): Track {
        if (song.fileName.isNotEmpty() && song.fileSize > 0) return song
        val address = song.localUri ?: return song
        val (name, size) = ask(Uri.parse(address))
        return song.copy(
            fileName = song.fileName.ifEmpty { name },
            fileSize = listOf(
                song.fileSize,
                size,
                app.library.sourceFor(app.importer.keyOf(Uri.parse(address)))?.size ?: 0
            ).firstOrNull { it > 0 } ?: 0
        )
    }

    private fun ask(address: Uri): Pair<String, Long> {
        if (address.scheme == "file") {
            val file = File(address.path.orEmpty())
            return if (file.isFile) file.name to file.length() else "" to 0L
        }
        return try {
            val (name, size) = app.contentResolver.nameAndSize(address) ?: (null to 0L)
            name.orEmpty() to size
        } catch (error: RuntimeException) {
            // A file on a storage that is away, or one that the app may no longer open.
            app.debugLog.add(
                DebugLog.Category.APP,
                "file of a song not read: ${DebugLog.describe(error)}"
            )
            "" to 0L
        }
    }
}
