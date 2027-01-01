package io.github.yyan115.opentune.data

import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import java.io.File
import java.io.OutputStream

/**
 * The file that the listener picked for a backup. It can hold an earlier backup, which stays until
 * there is a new one to put in its place.
 */
@UnstableApi
internal class PickedBackup(private val app: OpenTuneApp, private val destination: Uri) {
    /**
     * Saves what [write] gives. It reads the whole library, which can fail, so a file that holds
     * something is opened only after the backup is complete in a file of the app. A new file is
     * written directly, which needs no room on the phone. A file that was cut short does not stay.
     */
    fun save(write: (OutputStream) -> Unit) {
        val ready = if (holdsSomething()) File.createTempFile(PREFIX, null, app.cacheDir) else null
        var opened = false
        try {
            ready?.outputStream()?.use(write)
            app.contentResolver.openOutputStream(destination, "wt")!!.use { file ->
                opened = true
                if (ready == null) write(file) else ready.inputStream().use { it.copyTo(file) }
            }
        } catch (error: Exception) {
            // A cut file looks like a backup to the listener.
            if (opened) discard()
            throw error
        } finally {
            if (ready?.delete() == false) {
                app.debugLog.add(DebugLog.Category.APP, "prepared backup not deleted")
            }
        }
    }

    private fun holdsSomething(): Boolean = try {
        app.contentResolver.openInputStream(destination)?.use { it.read() >= 0 } == true
    } catch (error: Exception) {
        // A file that cannot be read now is written as a new one, and the writing says why not.
        app.debugLog.fault(Fault.BACKUP_FAILED, "earlier file not read", error)
        false
    }

    /**
     * Removes the file that a failed write left. A provider that refuses the removal gets an empty
     * file instead, which no restore takes for a backup. When that fails as well, the file stays
     * and the debug log says so.
     */
    private fun discard() {
        val removed = try {
            DocumentsContract.deleteDocument(app.contentResolver, destination)
        } catch (error: Exception) {
            app.debugLog.fault(Fault.BACKUP_FAILED, "cut file not removed", error)
            false
        }
        if (removed) return
        try {
            app.contentResolver.openOutputStream(destination, "wt")?.close()
        } catch (error: Exception) {
            app.debugLog.fault(Fault.BACKUP_FAILED, "cut file not emptied", error)
        }
    }

    private companion object {
        const val PREFIX = "backup"
    }
}
