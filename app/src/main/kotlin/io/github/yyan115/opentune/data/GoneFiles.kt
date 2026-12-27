package io.github.yyan115.opentune.data

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.WorkerThread
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.DocumentLocation
import io.github.yyan115.opentune.core.Track
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Tells a download whose file is gone from one whose storage is away for now, such as a memory card
 * that was taken out or that Android has not made ready yet after a restart. Android gives the same
 * error for both when the file is opened, so its storage is asked first. A file is gone only when
 * its folder answers and does not hold it, or when the folder itself is gone from a storage that is
 * there. Every other download can come back.
 */
@UnstableApi
class GoneFiles(private val app: OpenTuneApp, private val cards: File = File("/storage")) {
    private val music = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /**
     * The downloads of [downloads] whose file is gone. A picked folder is read once for all of its
     * files, so that thousands of them are not opened one after another.
     */
    @WorkerThread
    fun among(downloads: List<Track>): List<Track> =
        downloads.groupBy { storageOf(fileOf(it)) }.flatMap { (storage, songs) ->
            val held = held(storage)
            if (held == null) {
                app.debugLog.add(
                    DebugLog.Category.DL,
                    "${songs.size} downloads kept: storage not available"
                )
                emptyList()
            } else {
                songs.filter { song ->
                    fileOf(song).let { idOf(it) !in held && !app.downloadFiles.readable(it) }
                }
            }
        }

    /** Whether the storage of [file] is away, so that nobody can say what became of the file. */
    @WorkerThread
    fun isAway(file: Uri): Boolean = held(storageOf(file)) == null

    /** Whether [file] is gone together with everything in the folder that the listener picked. */
    @WorkerThread
    fun wentWithItsFolder(file: Uri): Boolean =
        DocumentsContract.isTreeUri(file) && held(storageOf(file))?.isEmpty() == true

    private fun fileOf(download: Track) = Uri.parse(download.localUri.orEmpty())

    /** The folder that holds [file]. Every file of the music folder has the same one. */
    private fun storageOf(file: Uri): Uri = when {
        DocumentsContract.isTreeUri(file) -> DocumentsContract.buildTreeDocumentUri(
            file.authority,
            DocumentsContract.getTreeDocumentId(file)
        )

        file.scheme == ContentResolver.SCHEME_FILE ->
            Uri.fromFile(File(file.path.orEmpty()).parentFile ?: File("/"))

        else -> music
    }

    private fun idOf(file: Uri): String? =
        if (DocumentsContract.isTreeUri(file)) DocumentsContract.getDocumentId(file) else null

    /**
     * The ids of the files that [storage] holds, or null when it is away. Only a picked folder
     * names its files. The files of another storage are opened when it is there.
     */
    private fun held(storage: Uri): Set<String>? = when {
        DocumentsContract.isTreeUri(storage) -> heldByFolder(storage)

        storage.scheme == ContentResolver.SCHEME_FILE -> emptySet<String>().takeIf {
            // A folder of the app itself is on no volume that can be taken out.
            Environment.getExternalStorageState(File(storage.path.orEmpty())) in
                READY + Environment.MEDIA_UNKNOWN
        }

        else -> emptySet<String>().takeIf { musicAnswers() }
    }

    private fun heldByFolder(tree: Uri): Set<String>? {
        val found = try {
            DocumentTreeReader(app, tree).ids(DocumentsContract.getTreeDocumentId(tree))
        } catch (error: IOException) {
            app.debugLog.add(
                DebugLog.Category.DL,
                "download folder not readable: ${DebugLog.describe(error)}"
            )
            null
        }
        // A provider of files that are not on the device can answer with nothing while it is away,
        // which the scan of a music folder does not trust either.
        val folder = DocumentKey.treeLocation(tree.toString())
            .takeIf { tree.authority == EXTERNAL_STORAGE }
            ?: return found?.takeIf { it.isNotEmpty() }
        val held = found ?: emptySet<String>().takeIf { wasDeleted(folder) }
        // The volume is asked after its files, so that a card that is taken out in between proves
        // nothing.
        return held.takeIf { ready(folder.volume) }
    }

    private fun ready(volume: String): Boolean {
        val volumes = app.getSystemService(StorageManager::class.java).storageVolumes
        return volumes.any {
            val same = if (volume == MAIN) it.isPrimary else volume.equals(it.uuid, true)
            same && it.state in READY
        }
    }

    /**
     * Whether [folder] was deleted, with its files. Its path tells, because the provider gives the
     * same answers for a folder that is gone and for one that the app may not open. Android takes
     * the access of the app away when a folder is deleted in the app for files, and it can mount a
     * storage a moment before its provider knows it. A path that Android does not let the app look
     * at is not gone.
     */
    private fun wasDeleted(folder: DocumentLocation): Boolean {
        val root = if (folder.volume == MAIN) {
            Environment.getExternalStorageDirectory()
        } else {
            // Android puts every card into this folder under the name of its volume.
            File(cards, folder.volume)
        }
        return Files.notExists(File(root, folder.segments.joinToString("/")).toPath()) &&
            Files.exists(root.toPath())
    }

    private fun musicAnswers(): Boolean = Environment.getExternalStorageState() in READY && try {
        // No row has this number. An answer without rows shows that Android has read the storage.
        val none = "${MediaStore.MediaColumns._ID}=-1"
        app.contentResolver.query(music, arrayOf(MediaStore.MediaColumns._ID), none, null, null)
            ?.use { true } ?: false
    } catch (error: RuntimeException) {
        app.debugLog.add(
            DebugLog.Category.DL,
            "music folder not readable: ${DebugLog.describe(error)}"
        )
        false
    }

    private companion object {
        const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

        /** The name of the main storage in the ids of its documents. */
        const val MAIN = "primary"

        val READY = setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
    }
}
