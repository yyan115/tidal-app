package io.github.yyan115.opentune.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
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

    // Held while a file of the music folder is made and noted, and while the ones without a note
    // are removed.
    private val noting = Any()

    private val music = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** Which downloads have lost their file for good. */
    val gone = GoneFiles(app)

    /**
     * A file that was written. [key] is the key of the same file as a folder scan would find it, so
     * that a scan can leave it out.
     */
    data class Stored(val uri: Uri, val key: String)

    /**
     * Creates the file of the song with [trackId], lets [write] fill it and returns where it lies.
     * The file is noted in [UnsavedFiles] while its song is not saved, and the note is there before
     * the file looks like a song. So a stop of the app at any moment leaves a file that the next
     * start knows. A failure and a stop of the job remove what was written, with its note. From the
     * last byte on, nothing here gives a stop of the job the chance to end the function: the caller
     * always gets the address of a file that is whole. A change of the dispatcher here would be
     * such a chance, so the caller runs it off the main thread.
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

    /**
     * Whether the folder of the downloads can take a file now. It is asked before a song is
     * fetched, because a song that has no folder is fetched for nothing.
     */
    @WorkerThread
    fun folderReady(): Boolean {
        val folder = app.settings.state.value.downloadFolder
        return if (DownloadFolder.isDefault(folder)) {
            !gone.isAway(music)
        } else {
            usable(Uri.parse(folder))
        }
    }

    /**
     * Whether the downloads need the access to the folder [tree]: new ones go there, or finished
     * ones lie in it.
     */
    fun needs(tree: String): Boolean = app.settings.state.value.downloadFolder == tree ||
        app.library.localTracks().any {
            it.isDownload && it.localUri.orEmpty().startsWith("$tree/document/")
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
        synchronized(writing) { writing.add(entry.name) }
        try {
            cutFiles.add(entry)
            val temporary = createDocument(parent, TEMPORARY_MIME, entry.name)
            if (temporary == null) {
                cutFiles.remove(entry)
                throw DownloadFolderUnavailableException()
            }
            if (!canRename(temporary)) {
                // The provider keeps the name that a file is created with. Such a file is written
                // under the name of the song.
                deleteCutFile(temporary, entry)
                return writeUnderFinalName(parent, entry, trackId, name, mime, write)
            }
            var written = temporary
            try {
                (
                    resolver.openOutputStream(temporary, "w")
                        ?: throw IOException("The audio file could not be opened.")
                    ).use { write(it) }
                // The address of the file under the name of the song is known only after the
                // rename. The record says before it how to find the file.
                cutFiles.add(entry.copy(whole = whole(temporary, name)))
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

    /**
     * Whether the provider can give [document] another name. A folder that went away after the
     * document was made has no answer, and the document stays on record until the folder is back.
     */
    private fun canRename(document: Uri): Boolean = app.contentResolver.query(
        document,
        arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
        null,
        null,
        null
    )?.use {
        it.moveToFirst() &&
            it.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0
    } ?: throw DownloadFolderUnavailableException()

    /**
     * What tells the whole file at [document] from every other file once it has the name [name].
     * Null when its provider does not say how long the file is and when it was changed.
     */
    private fun whole(document: Uri, name: String): CutFileRecord.Whole? =
        app.contentResolver.query(
            document,
            arrayOf(
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ),
            null,
            null,
            null
        )?.use {
            if (it.moveToFirst() && !it.isNull(0) && !it.isNull(1)) {
                CutFileRecord.Whole(name, it.getLong(0), it.getLong(1))
            } else {
                null
            }
        }

    /**
     * Writes a file of the picked folder under the name of the song at once. A provider that cannot
     * rename a file leaves no other way. [entry] stays on record until the file is noted, so that
     * the empty file is found when the app is stopped between the two.
     */
    private suspend fun writeUnderFinalName(
        parent: Uri,
        entry: CutFileRecord.Entry,
        trackId: String,
        name: String,
        mime: String,
        write: suspend (OutputStream) -> Unit
    ): Stored {
        cutFiles.add(entry.copy(whole = CutFileRecord.Whole(name, size = 0, modified = 0)))
        val uri = createDocument(parent, mime, name)
        if (uri == null) {
            cutFiles.remove(entry)
            throw DownloadFolderUnavailableException()
        }
        val note = UnsavedFiles.Entry(trackId, uri.toString())
        try {
            unsaved.add(note)
            cutFiles.remove(entry)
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
            check(DocumentsContract.deleteDocument(app.contentResolver, document)) { KEPT }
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
     * Removes the files that a stop of the app left before they were noted in [UnsavedFiles]. It
     * leaves the files alone that are written now.
     */
    fun removeUnfinished() {
        removeCutFiles()
        removePendingFiles()
    }

    /**
     * Removes the files that an interrupted download left in a picked folder. Only a file that is
     * on record is removed, so a file of the listener is never touched.
     */
    private fun removeCutFiles() {
        // The record is read first. A download adds a name to the files that are written before it
        // puts it on record, so each name on record that a download still writes is seen as busy.
        val recorded = cutFiles.entries()
        val busy = synchronized(writing) { writing.toSet() }
        for (entry in recorded.filter { it.name !in busy }) {
            try {
                leftBehind(entry).forEach {
                    check(DocumentsContract.deleteDocument(app.contentResolver, it)) { KEPT }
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

    /**
     * The files of [entry] in its folder. A file that has the name of its song already is one of
     * them only while no song holds it and no note names it.
     */
    private fun leftBehind(entry: CutFileRecord.Entry): List<Uri> {
        val tree = Uri.parse(entry.folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        return app.contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ),
            null,
            null,
            null
        )?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))
                    val name = rows.getString(1).orEmpty()
                    val renamed = !rows.isNull(2) &&
                        entry.whole?.isFile(name, rows.getLong(2), rows.getLong(3)) == true
                    if (name == entry.name || (renamed && !known(uri))) add(uri)
                }
            }
        } ?: throw IOException("The picked folder could not be read.")
    }

    private fun known(document: Uri) = document.toString().let { address ->
        app.library.isDownloadFile(DocumentKey.of(address)) ||
            unsaved.entries().any { it.uri == address }
    }

    /**
     * Removes the files that the app began in the music folder and that have no note. Android keeps
     * such a file hidden and removes it by itself only after a week.
     */
    private fun removePendingFiles() = synchronized(noting) {
        val noted = unsaved.entries().mapTo(HashSet()) { it.uri.substringAfterLast('/') }
        pendingFiles().filter { it.lastPathSegment !in noted }.forEach {
            // Without a row the file is gone already.
            val _ = app.contentResolver.delete(it, null, null)
        }
    }

    private fun pendingFiles(): List<Uri> {
        val where = "${MediaStore.MediaColumns.IS_PENDING}=1 AND " +
            "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=? AND " +
            "${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        val values = arrayOf(app.packageName, "$FOLDER/")
        val columns = arrayOf(MediaStore.MediaColumns._ID)
        val rows = if (Build.VERSION.SDK_INT >= 30) {
            app.contentResolver.query(
                music,
                columns,
                Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values)
                },
                null
            )
        } else {
            @Suppress("DEPRECATION")
            val all = MediaStore.setIncludePending(music)
            app.contentResolver.query(all, columns, where, values, null)
        }
        return rows?.use {
            buildList {
                while (it.moveToNext()) add(ContentUris.withAppendedId(music, it.getLong(0)))
            }
        }.orEmpty()
    }

    /**
     * Makes the row of a file of the music folder and notes the file, in one step for
     * [removePendingFiles].
     */
    private fun createNoted(trackId: String, values: ContentValues): UnsavedFiles.Entry =
        synchronized(noting) {
            val uri = app.contentResolver.insert(music, values)
                ?: throw IOException("The audio file could not be created.")
            UnsavedFiles.Entry(trackId, uri.toString()).also {
                try {
                    unsaved.add(it)
                } catch (error: IOException) {
                    unsaved.discard(it)
                    throw error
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
        val note = createNoted(trackId, values)
        val uri = Uri.parse(note.uri)
        try {
            (
                resolver.openOutputStream(uri, "w")
                    ?: throw IOException("The audio file could not be opened.")
                ).use { write(it) }
            // An entry that stays pending is hidden from every other app, and Android removes it
            // with its file after a week.
            val shown = resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) },
                null,
                null
            )
            if (shown == 0) throw IOException("The audio file could not be made visible.")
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
     * of an earlier install. A file that is not found gives the answer of [missing].
     */
    fun delete(uri: Uri, missing: () -> Boolean = { true }) = withDownloadFile(uri, missing) {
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
     * Whether the file can be read now. A file that the listener removed, that a new install cannot
     * open, or whose storage is away cannot. [gone] tells whether it can come back.
     */
    fun readable(uri: Uri): Boolean = withDownloadFile(uri, missing = { false }) {
        if (uri.scheme == "file") {
            File(uri.path.orEmpty()).canRead()
        } else {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }
    }

    /**
     * Runs [action] on a download file. A file that Android does not let the app touch gives false,
     * and a file that is not found gives the answer of [missing]. Both are written down, as a
     * download that is gone or locked is what a listener reports.
     */
    private fun withDownloadFile(uri: Uri, missing: () -> Boolean, action: () -> Boolean): Boolean =
        try {
            action()
        } catch (error: Exception) {
            val answer = when (error) {
                is SecurityException -> false
                is java.io.FileNotFoundException, is IllegalArgumentException -> missing()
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
        private const val KEPT = "The file was not removed."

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
