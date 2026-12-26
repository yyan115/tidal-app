package io.github.yyan115.opentune.data

import android.content.Intent
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.DocumentsContract
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.DocumentKey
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The scan that runs for each folder. A scan enters and leaves this map together with its state
     * in [scans], under the lock of the map.
     */
    private val jobs = HashMap<String, Job>()
    private val mutable = MutableStateFlow<Map<String, ScanState>>(emptyMap())
    val scans = mutable.asStateFlow()

    /** Keeps access to a folder that the listener picked, adds it and scans it. */
    fun add(tree: Uri): LocalFolder {
        app.contentResolver.takePersistableUriPermission(
            tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        val folder = app.library.addFolder(tree.toString(), displayName(tree))
        rescan(folder)
        return folder
    }

    fun remove(id: String) {
        val folder = app.library.folders().firstOrNull { it.id == id }
        val scanning = synchronized(jobs) {
            jobs.remove(id)?.also { it.cancel() }.also { mutable.update { states -> states - id } }
        }
        try {
            app.library.removeFolder(id)
        } catch (error: Exception) {
            // The folder stays in the library with its access, and a scan that ran goes on.
            if (scanning != null && folder != null) rescan(folder)
            throw error
        }
        folder?.let {
            runCatching {
                app.contentResolver.releasePersistableUriPermission(
                    Uri.parse(it.uri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
                .onFailure { failed ->
                    app.debugLog.add(
                        DebugLog.Category.APP,
                        "folder permission not released: ${DebugLog.describe(failed)}"
                    )
                }
        }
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

    /**
     * Scans every folder that was not scanned during the last [maxAgeMs], and every folder when
     * files were read by an older importer.
     */
    fun rescanStale(maxAgeMs: Long = 24 * 3600_000L) {
        val now = System.currentTimeMillis()
        val _ = app.library.mergeFilesIntoDownloads()
        val outdated = app.library.outdatedFiles(LocalImporter.VERSION).isNotEmpty()
        app.library.folders().filter { outdated || now - it.scannedAt > maxAgeMs }.forEach(::rescan)
        if (outdated) scope.launch { refreshFiles() }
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
                app.library.sourceFor(DocumentKey.of(uri.toString()))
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
        for (file in scanner.audioFiles(DocumentsContract.getTreeDocumentId(tree))) {
            job.ensureActive()
            val entry = file.entry
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.documentId)
            val key = DocumentKey.of(uri.toString())
            // A file that a download became is a track already, so a scan of the music folder does
            // not add it a second time.
            if (app.library.isDownloadFile(key)) continue
            val known = app.library.sourceFor(key)
            val song = known?.let { app.library.get(it.trackId) }
            val unchanged = known != null && known.version >= LocalImporter.VERSION &&
                known.modified == entry.modified && known.size == entry.size
            // A file that the player cannot read has a record and no song.
            val id = if (unchanged) {
                song?.id
            } else {
                runCatching {
                    val cover = file.cover?.let {
                        DocumentsContract.buildDocumentUriUsingTree(tree, it.documentId)
                    }
                    app.importer.import(uri, entry.modified, entry.size, cover).id
                }.getOrElse {
                    if (it is CancellationException) throw it
                    app.debugLog.fault(Fault.IMPORT_FAILED, "file of a music folder", it)
                    // A file that cannot be read is not tried again until it changes. A new file is
                    // tried again when its provider does not say when it changed, and when the
                    // fault may pass.
                    if (song != null || (entry.modified > 0 && app.importer.refuses(uri))) {
                        record(
                            LocalSource(
                                key,
                                known?.trackId ?: LocalImporter.idFor(key),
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
            if (id != null) seen += id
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
        app.library.recordScan(folder.id, seen, complete = scanner.failed.isEmpty())
    }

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
