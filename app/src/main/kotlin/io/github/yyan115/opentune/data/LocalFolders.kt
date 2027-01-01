package io.github.yyan115.opentune.data

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.DocumentsContract
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.SavedQueueFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * The songs that a scan reads from files of the phone and that the library did not hold before.
 * The ids of those before are read when the scan first reads a file, so a scan of files that did
 * not change needs no such list.
 */
private class NewSongs(private val before: Lazy<Set<String>>) {
    val read = LinkedHashMap<String, Track>()

    fun noteTheSongsBefore() {
        val _ = before.value
    }

    fun add(song: Track) {
        if (song.id !in before.value) read[song.id] = song
    }
}

/**
 * The state of a folder scan. [found] counts the audio files seen so far. [failed] means that the
 * folder could not be read.
 */
data class ScanState(val found: Int = 0, val running: Boolean = true, val failed: Boolean = false)

/**
 * Folders on the device that hold music. Each one is scanned when it is added and again when it is
 * older than a day.
 */
@androidx.media3.common.util.UnstableApi
class LocalFolders(private val app: OpenTuneApp) {
    /** Where the scans and the reads of files run. A test waits for them here. */
    internal val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + libraryGuard({ app.debugLog }))

    /**
     * The scan that runs for each folder. A scan enters and leaves this map together with its state
     * in [scans], under the lock of the map.
     */
    private val jobs = HashMap<String, Job>()
    private val mutable = MutableStateFlow<Map<String, ScanState>>(emptyMap())
    val scans = mutable.asStateFlow()

    private val access get() = PickedAccess(app, app.debugLog)

    // The pictures that the last scan of each folder dealt with, see [ShownCovers].
    private val pictureNotes
        get() = app.getSharedPreferences("folder_pictures", Context.MODE_PRIVATE)

    /** Keeps access to a folder that the listener picked, adds it and scans it. */
    fun add(tree: Uri): LocalFolder {
        access.takeFolder(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val folder = app.library.addFolder(tree.toString(), displayName(tree))
        rescan(folder)
        return folder
    }

    /** Removes a folder and gives the ids of the songs that left the library with it. */
    @IgnorableReturnValue
    fun remove(id: String): List<String> {
        val folder = app.library.folders().firstOrNull { it.id == id }
        val scanning = synchronized(jobs) {
            jobs.remove(id)?.also { it.cancel() }.also { mutable.update { states -> states - id } }
        }
        val songs = try {
            app.library.removeFolder(id)
        } catch (error: Exception) {
            // The folder stays in the library with its access, and a scan that ran goes on.
            if (scanning != null && folder != null) rescan(folder)
            throw error
        }
        // Downloads in the folder, or to come into it, are read with the same access.
        folder?.takeIf { !app.downloadFiles.needs(it.uri) }?.let {
            access.release(Uri.parse(it.uri))
        }
        pictureNotes.edit().remove(id).apply()
        return songs
    }

    /**
     * Scans a folder, unless a scan of it runs. A scan gives up its place in the same step that
     * changes its state, so a request that follows the end of a scan is taken, and two requests at
     * the same time start one scan.
     */
    fun rescan(folder: LocalFolder) {
        synchronized(jobs) {
            if (folder.id in jobs) return
            val next = scope.launch(start = CoroutineStart.LAZY) {
                val job = coroutineContext.job
                var failed = false
                try {
                    scan(folder, job)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    app.debugLog.fault(Fault.FOLDER_SCAN_FAILED, null, error)
                    failed = true
                } finally {
                    ended(folder.id, job, failed)
                }
            }
            jobs[folder.id] = next
            mutable.update { it + (folder.id to ScanState()) }
            next.start()
        }
    }

    /**
     * Shows how far a scan is. A scan whose folder was removed has lost its place, and it changes
     * nothing.
     */
    private fun progress(id: String, job: Job, found: Int) = synchronized(jobs) {
        if (jobs[id] === job) mutable.update { it + (id to ScanState(found = found)) }
    }

    private fun ended(id: String, job: Job, failed: Boolean) = synchronized(jobs) {
        if (jobs.remove(id, job)) {
            mutable.update {
                if (failed) {
                    it + (id to ScanState(running = false, failed = true))
                } else {
                    it - id
                }
            }
        }
    }

    // Once for each start of the app, however often the screen asks for the scans.
    private val leftOverPictures by lazy {
        scope.launch {
            try {
                app.library.removeCoversLeftBefore(app.startedAt)
            } catch (error: SQLiteException) {
                app.debugLog.fault(Fault.LIBRARY_WRITE_FAILED, "old pictures not deleted", error)
            }
        }
    }

    /**
     * Scans every folder that was not scanned during the last [maxAgeMs], and every folder with a
     * file that an older importer read. A folder that is away keeps such files, and the others are
     * not scanned on its account.
     */
    fun rescanStale(maxAgeMs: Long = 24 * 3600_000L) {
        val _ = leftOverPictures
        val now = System.currentTimeMillis()
        app.library.joinFilesOfTheAudioList(app) { SavedQueueFiles(app).songIds(app.debugLog) }
        val _ = app.library.mergeFilesIntoDownloads { app.tidal.accountId }
        val outdated = app.library.outdatedFiles(LocalImporter.VERSION).mapTo(HashSet(), Track::id)
        // A scan that lies ahead of the clock is one from a wrong clock, and is done again.
        app.library.folders().filter { folder ->
            now - folder.scannedAt !in 0..maxAgeMs ||
                app.library.folderTrackIds(folder.id).any(outdated::contains)
        }.forEach(::rescan)
        if (outdated.isNotEmpty()) scope.launch { refreshFiles() }
    }

    /**
     * Reads again the files that the listener added by hand and that an older importer read, which
     * no scan reaches.
     */
    suspend fun refreshFiles() {
        val inFolders = app.library.folderFileIds()
        for (track in app.library.outdatedFiles(LocalImporter.VERSION)) {
            if (track.id in inFolders) continue
            val uri = track.localUri?.let(Uri::parse) ?: continue
            runCatching { app.importer.import(uri, direct = true) }.onFailure {
                if (it is CancellationException) throw it
                app.debugLog.fault(Fault.IMPORT_FAILED, "file added by hand", it)
                app.library.sourceFor(app.importer.keyOf(uri))
                    ?.let { source -> record(source.copy(version = LocalImporter.VERSION)) }
            }
        }
    }

    /**
     * Records how a file was read. A library that cannot be written, as with a full storage, keeps
     * the old record, and the file is read again next time.
     */
    private fun record(source: LocalSource) = try {
        app.library.recordSource(source)
    } catch (error: SQLiteException) {
        app.debugLog.fault(Fault.IMPORT_FAILED, "record of a file", error)
    }

    private suspend fun scan(folder: LocalFolder, job: Job) {
        val tree = Uri.parse(folder.uri)
        val scanner = FolderScanner(DocumentTreeReader(app, tree))
        val seen = linkedSetOf<String>()
        // A song is noted for the folder as soon as it is found, so that a removal finds it.
        val noted = app.library.folderTrackIds(folder.id)
        val new = NewSongs(lazy { app.library.deviceSongIds() })
        val shownBefore = pictureNotes.getStringSet(folder.id, null).orEmpty()
        val covers = ShownCovers(CoverFiles(app), shownBefore)
        for (file in scanner.audioFiles(DocumentsContract.getTreeDocumentId(tree))) {
            job.ensureActive()
            songOf(tree, folder.id, noted, file, covers, new)?.let { id ->
                seen += id
                if (id !in noted) app.library.addToFolder(folder.id, id)
            }
            if (seen.size % 10 == 0) progress(folder.id, job, seen.size)
        }
        // A folder that answers with nothing while it held music before is not trusted. The card
        // may be missing, and the listener may not have emptied it.
        if (seen.isEmpty() && app.library.folderTrackIds(folder.id).isNotEmpty()) {
            throw java.io.IOException("The folder is empty. Its files were kept.")
        }
        if (scanner.failed.isNotEmpty()) {
            app.debugLog.add(
                DebugLog.Category.APP,
                "folder scan incomplete: ${scanner.failed.size} folders unreadable: " +
                    "${scanner.causes.groupingBy { it }.eachCount().entries
                        .joinToString { "${it.value} × ${it.key}" }}"
            )
        }
        app.library.changeArtwork(covers.changed)
        val moved = app.library.recordScan(
            folder.id,
            seen,
            complete = scanner.failed.isEmpty(),
            fresh = new.read
        )
        if (covers.notes != shownBefore) {
            pictureNotes.edit().putStringSet(folder.id, covers.notes).apply()
        }
        // A file that was added by hand and then moved is read with the access to its folder now.
        moved.forEach { access.release(Uri.parse(it)) }
    }

    /** Whether the file with the key [key] is a download that the library has a song of. */
    private fun isDownload(key: String) =
        app.library.downloadTrackIdFor(key)?.let(app.library::get) != null

    /**
     * The song of [file] of the folder [folder], which holds the songs [noted]. The file is read
     * again when it changed, and when its song is gone from the library. Null for a file that is
     * no song of the folder.
     */
    private suspend fun songOf(
        tree: Uri,
        folder: String,
        noted: Set<String>,
        file: ScannedFile,
        covers: ShownCovers,
        new: NewSongs
    ): String? {
        val entry = file.entry
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.documentId)
        // The record of a file is under the key that the importer gave it, which for a file below
        // Downloads is the key of its place and not of its address.
        val key = app.importer.keyOf(uri)
        // A file that a download became is a track already, so a scan of the music folder does
        // not add it a second time. A download whose song is gone is listed as a file.
        val address = DocumentKey.of(uri.toString())
        if (listOf(address, key).any { isDownload(it) }) return null
        val known = app.library.sourceFor(key)
        val song = known?.let { app.library.get(it.trackId) }
        // A file that the player cannot read has a record and no song, and no folder holds it. A
        // folder that holds the id of a record without a song lost the song, such as by a repair.
        if (known != null && known.version >= LocalImporter.VERSION &&
            known.modified == entry.modified && known.size == entry.size &&
            (song != null || known.trackId !in noted)
        ) {
            val picture = file.cover
            if (song != null && picture != null) {
                covers.show(picture, song) { folderCover(tree, picture) }
            }
            return song?.id
        }
        new.noteTheSongsBefore()
        return runCatching {
            val cover = file.cover?.let { folderCover(tree, it) }
            app.importer.import(uri, entry.modified, entry.size, cover, folder = folder)
                .also(new::add).id
        }.getOrElse {
            if (it is CancellationException) throw it
            app.debugLog.fault(Fault.IMPORT_FAILED, "file of a music folder", it)
            // A file that cannot be read is not tried again until it changes. A new file is tried
            // again when its provider does not say when it changed, and when the fault may pass.
            if (song != null || (entry.modified > 0 && app.importer.refuses(uri))) {
                record(
                    LocalSource(
                        key,
                        known?.trackId ?: app.importer.freeId(key),
                        entry.modified,
                        entry.size,
                        LocalImporter.VERSION,
                        known?.direct == true
                    )
                )
            }
            song?.id
        }
    }

    private fun folderCover(tree: Uri, entry: TreeEntry) = FolderCover(
        DocumentsContract.buildDocumentUriUsingTree(tree, entry.documentId),
        entry.modified,
        entry.size
    )

    private fun displayName(tree: Uri): String = runCatching {
        val document = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        app.contentResolver.query(
            document,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.onFailure {
        app.debugLog.add(DebugLog.Category.APP, "folder name unreadable: ${DebugLog.describe(it)}")
    }.getOrNull()
        ?: tree.lastPathSegment?.substringAfterLast(':')?.ifBlank { null } ?: "Music"
}
