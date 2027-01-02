package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Gives [use] a copy of the backup that [open] reads, made in a file of the app. A restore reads a
 * backup twice, and with a copy a file that fails while it is read, such as on a stick that is
 * pulled out, has changed nothing. A phone without room for the copy gives the file itself.
 */
@UnstableApi
internal fun <T> OpenTuneApp.withCopyOfBackup(
    open: () -> InputStream,
    use: (() -> InputStream) -> T
): T {
    val copy = File.createTempFile("restore", null, cacheDir)
    try {
        val whole = open().use { source -> copy.outputStream().use { source.fits(it) } }
        if (!whole) debugLog.add(DebugLog.Category.APP, "no room for a copy of the backup")
        return use(if (whole) copy::inputStream else open)
    } finally {
        if (!copy.delete()) debugLog.add(DebugLog.Category.APP, "copy of a backup not deleted")
    }
}

/** Copies everything to [target] and says whether it all fitted. A failure to read is thrown. */
@UnstableApi
private fun InputStream.fits(target: OutputStream): Boolean {
    val source = BackupManager.WatchedInput(this)
    return try {
        val _ = source.copyTo(target)
        true
    } catch (error: IOException) {
        //noinspection SilentCatch: thrown on, or the caller writes it to the log
        if (source.failure != null) throw error
        false
    }
}
