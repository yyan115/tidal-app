package io.github.yyan115.opentune.data

import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.WorkerThread
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.DocumentKey
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * The folder that the listener picked for downloads cannot be written to. It may have been removed,
 * or the access to it may have been withdrawn.
 */
class DownloadFolderUnavailableException(cause: Throwable? = null) :
    IOException("The download folder is not available.", cause)

/** An output that fails with the error of every write, as a storage without room does. */
private class FailingOutput(private val failure: () -> IOException) : OutputStream() {
    override fun write(byte: Int) = throw failure()
    override fun write(bytes: ByteArray, offset: Int, length: Int) = throw failure()
}

/**
 * Keeps a finished download as one audio file in the Music/OpenTune folder, where every file
 * manager and music player sees it. Android lets an app add its own audio files to the music folder
 * without a permission.
 */
@UnstableApi
class DownloadFiles(private val app: OpenTuneApp) {
    private val cutFiles = CutFileRecord(File(app.filesDir, "cut-download-files.txt"))

    // The names of the files that are written now, which are not cut files yet.
    private val writing = mutableSetOf<String>()

    /**
     * A file that was written. [key] is the key of the same file as a folder scan would find it, so
     * that a scan can leave it out.
     */
    data class Stored(val uri: Uri, val key: String)

    /**
     * Creates the file of the song with [trackId], lets [write] fill it and returns where it lies.
     * The file is noted in [UnsavedFiles] from the moment in which its address is known until its
     * song is saved. A failure and a stop of the job remove what was written, with its note. From
     * the last byte on, nothing here gives a stop of the job the chance to end the function: the
     * caller always gets the address of a file that is whole. A change of the dispatcher here would
     * be such a chance, so the caller runs it off the main thread.
     */
    @WorkerThread
    suspend fun create(
        trackId: String,
        name: String,
        mime: String,
        write: suspend (OutputStream) -> Unit
    ): Stored {
        val folder = app.settings.state.value.downloadFolder
        val output = writing(write)
        return if (DownloadFolder.isDefault(folder)) {
            createInMediaStore(trackId, name, mime, output)
        } else {
            createInPickedFolder(Uri.parse(folder), trackId, name, mime, output)
        }
    }

    private val unsaved get() = app.downloads.unsaved

    /**
     * What every write to a download file ends with, instead of the write. Tests put the error of a
     * storage without room here. Null writes the file.
     */
    @androidx.annotation.VisibleForTesting
    @Volatile var writeFailure: (() -> IOException)? = null

    private fun writing(write: suspend (OutputStream) -> Unit): suspend (OutputStream) -> Unit =
        { output ->
            val failure = writeFailure
            if (failure == null) {
                write(output)
            } else {
                write(FailingOutput(failure))
            }
        }

    /** Whether files can be created in the folder that the listener picked. */
    fun usable(tree: Uri): Boolean = try {
        val document = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        app.contentResolver.query(
            document,
            arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
            null,
            null,
            null
        )?.use {
            it.moveToFirst() &&
                it.getInt(0) and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
        } ?: false
    } catch (error: Exception) {
        app.debugLog.fault(Fault.DOWNLOAD_FOLDER_UNUSABLE, "folder not writable", error)
        false
    }

    private suspend fun createInPickedFolder(
        tree: Uri,
        trackId: String,
        name: String,
        mime: String,
        write: suspend (OutputStream) -> Unit
    ): Stored {
        val resolver = app.contentResolver
        val parent = try {
            DocumentsContract.buildDocumentUriUsingTree(
                tree,
                DocumentsContract.getTreeDocumentId(tree)
            )
        } catch (error: IllegalArgumentException) {
            throw DownloadFolderUnavailableException(error)
        }
        removeCutFiles()
        // The file is written under a name of its own and gets the name of the song when it is
        // whole, so that an app that is stopped meanwhile leaves no file that looks like a song.
        // The name is recorded first, so that the next download finds what was left.
        val entry = CutFileRecord.Entry(tree.toString(), CutFileRecord.temporaryName())
        cutFiles.add(entry)
        synchronized(writing) { writing.add(entry.name) }
        try {
            val temporary = createDocument(parent, TEMPORARY_MIME, entry.name)
            if (temporary == null) {
                cutFiles.remove(entry)
                throw DownloadFolderUnavailableException()
            }
            if (!canRename(temporary)) {
                // The provider keeps the name that a file is created with. Such a file is written
                // under the name of the song.
                deleteCutFile(temporary, entry)
                return writeUnderFinalName(parent, trackId, name, mime, write)
            }
            var written = temporary
            try {
                (
                    resolver.openOutputStream(temporary, "w")
                        ?: throw IOException("The audio file could not be opened.")
                    ).use { write(it) }
                // The provider adds a number to a name that is taken, and its own key is read from
                // the address that it returns.
                written = DocumentsContract.renameDocument(resolver, temporary, name)
                    ?: throw IOException("The audio file could not be named.")
                unsaved.add(UnsavedFiles.Entry(trackId, written.toString()))
                // A name that stays on record finds no file at the next download, so the song is
                // kept.
                try {
                    cutFiles.remove(entry)
                } catch (error: IOException) {
                    app.debugLog.fault(
                        Fault.FILE_DELETE_FAILED,
                        "record of a cut file in the picked folder",
                        error
                    )
                }
                return Stored(written, DocumentKey.of(written.toString()))
            } catch (error: Exception) {
                deleteCutFile(written, entry)
                throw error
            }
        } finally {
            synchronized(writing) { writing.remove(entry.name) }
        }
    }

    /** Creates a file in the picked folder, or gives null when the folder cannot be written to. */
    private fun createDocument(parent: Uri, mime: String, name: String): Uri? = try {
        DocumentsContract.createDocument(app.contentResolver, parent, mime, name)
    } catch (error: Exception) {
        if (error !is SecurityException && error !is IllegalArgumentException &&
            error !is java.io.FileNotFoundException && error !is UnsupportedOperationException
        ) {
            throw error
        }
        app.debugLog.fault(
            Fault.DOWNLOAD_FOLDER_UNUSABLE,
            "file not created in the picked folder",
            error
        )
        null
    }

    private fun canRename(document: Uri): Boolean = app.contentResolver.query(
        document,
        arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
        null,
        null,
        null
    )?.use {
        it.moveToFirst() &&
            it.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0
    } ?: false

    /**
     * Writes a file of the picked folder under the name of the song at once. A provider that cannot
     * rename a file leaves no other way.
     */
    private suspend fun writeUnderFinalName(
        parent: Uri,
        trackId: String,
        name: String,
        mime: String,
        write: suspend (OutputStream) -> Unit
    ): Stored {
        val uri = createDocument(parent, mime, name) ?: throw DownloadFolderUnavailableException()
        val note = UnsavedFiles.Entry(trackId, uri.toString())
        try {
            unsaved.add(note)
            (
                app.contentResolver.openOutputStream(uri, "w")
                    ?: throw IOException("The audio file could not be opened.")
                ).use { write(it) }
            return Stored(uri, DocumentKey.of(uri.toString()))
        } catch (error: Exception) {
            unsaved.discard(note)
            throw error
        }
    }

    /** Removes a file that is not complete. Its name stays on record when that fails. */
    private fun deleteCutFile(document: Uri, entry: CutFileRecord.Entry) {
        runCatching {
            DocumentsContract.deleteDocument(app.contentResolver, document)
            cutFiles.remove(entry)
        }.onFailure {
            app.debugLog.fault(
                Fault.FILE_DELETE_FAILED,
                "unfinished file in the picked folder",
                it
            )
        }
    }

    /**
     * Removes the files that an interrupted download left in a picked folder. Only a file whose
     * name is on record is removed, so a file of the listener is never touched.
     */
    private fun removeCutFiles() {
        val busy = synchronized(writing) { writing.toSet() }
        for (entry in cutFiles.entries().filter { it.name !in busy }) {
            try {
                val tree = Uri.parse(entry.folder)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree,
                    DocumentsContract.getTreeDocumentId(tree)
                )
                val found = app.contentResolver.query(
                    children,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    generateSequence { if (cursor.moveToNext()) cursor else null }
                        .filter { it.getString(1) == entry.name }.map { it.getString(0) }.toList()
                } ?: throw IOException("The picked folder could not be read.")
                found.forEach {
                    DocumentsContract.deleteDocument(
                        app.contentResolver,
                        DocumentsContract.buildDocumentUriUsingTree(tree, it)
                    )
                }
                cutFiles.remove(entry)
            } catch (error: Exception) {
                // The folder may be away for now, such as a memory card that was taken out.
                app.debugLog.fault(
                    Fault.FILE_DELETE_FAILED,
                    "cut file in the picked folder",
                    error
                )
            }
        }
    }

    private suspend fun createInMediaStore(
        trackId: String,
        name: String,
        mime: String,
        write: suspend (OutputStream) -> Unit
    ): Stored {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            values
        )
            ?: throw IOException("The audio file could not be created.")
        val note = UnsavedFiles.Entry(trackId, uri.toString())
        try {
            unsaved.add(note)
            (
                resolver.openOutputStream(uri, "w")
                    ?: throw IOException("The audio file could not be opened.")
                ).use { write(it) }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) },
                null,
                null
            )
            // The system adds a number to a name that is taken, so the name that was kept is read
            // back.
            val kept = resolver.query(
                uri,
                arrayOf(MediaStore.Audio.Media.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: name
            return Stored(uri, keyOf(kept))
        } catch (error: Exception) {
            unsaved.discard(note)
            throw error
        }
    }

    /**
     * Removes the file. Returns false when Android does not let the app remove it, as with a file
     * of an earlier install.
     */
    fun delete(uri: Uri): Boolean = withDownloadFile(uri, missing = true) {
        if (uri.scheme == "file") {
            File(uri.path.orEmpty()).let { !it.exists() || (ours(it) && it.delete()) }
        } else if (DocumentsContract.isDocumentUri(app, uri)) {
            DocumentsContract.deleteDocument(app.contentResolver, uri)
        } else {
            app.contentResolver.delete(uri, null, null) >= 0
        }
    }

    /**
     * Only the download folder and the private folder of earlier versions hold files that the app
     * may remove.
     */
    private fun ours(file: File): Boolean {
        val path = file.canonicalPath
        return listOf(
            File(app.filesDir, "downloads"),
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "OpenTune"
            )
        ).any { path.startsWith(it.canonicalPath + "/") }
    }

    /**
     * Whether the file can be read now. A file that the listener removed, or that a new install
     * cannot open, cannot.
     */
    fun readable(uri: Uri): Boolean = withDownloadFile(uri, missing = false) {
        if (uri.scheme == "file") {
            File(uri.path.orEmpty()).canRead()
        } else {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }
    }

    /**
     * Runs [action] on a download file. A file that Android does not let the app touch gives false,
     * and a file that is gone gives [missing]. Both are written down, as a download that is gone or
     * locked is what a listener reports.
     */
    private fun withDownloadFile(uri: Uri, missing: Boolean, action: () -> Boolean): Boolean = try {
        action()
    } catch (error: Exception) {
        val answer = when (error) {
            is SecurityException -> false
            is java.io.FileNotFoundException, is IllegalArgumentException -> missing
            else -> throw error
        }
        app.debugLog.add(
            DebugLog.Category.DL,
            "download file ${if (error is SecurityException) "not accessible" else "missing"}: ${error.javaClass.simpleName}"
        )
        answer
    }

    companion object {
        const val FOLDER = "Music/OpenTune"

        // A generic type, so that a provider adds no extension to the name of a file that is not
        // complete.
        private const val TEMPORARY_MIME = "application/octet-stream"

        /**
         * The key that a folder scan gives to a file of the download folder on the main storage.
         */
        fun keyOf(fileName: String) =
            "com.android.externalstorage.documents|primary:$FOLDER/$fileName"
    }
}
