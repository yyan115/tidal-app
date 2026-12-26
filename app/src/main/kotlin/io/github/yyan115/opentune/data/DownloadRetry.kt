package io.github.yyan115.opentune.data

import android.database.sqlite.SQLiteFullException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import io.github.yyan115.opentune.core.ServiceException
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Which downloads that broke off are run again, and how often. A lost connection and a service that
 * is busy or down pass by. The tries are counted while the app runs, so a download has its full
 * number of tries again after the app was closed.
 */
@UnstableApi
object DownloadRetry {
    /** The tries of one download before it counts as failed. */
    const val TRIES = 5

    /** The wait before the next try. It grows by this much with every try. */
    const val WAIT_SECONDS = 10L

    private val failures = ConcurrentHashMap<String, Int>()

    /** Whether [error] can be gone at the next try. */
    fun passes(error: Throwable): Boolean = when (error) {
        is DownloadFolderUnavailableException, is FileNotFoundException -> false

        // An error of the storage of the device stays: the next try would fetch the song again and
        // stop at the same place.
        is IOException -> !storageFailed(error)

        is ServiceException -> error.status == 408 || error.status == 429 || error.status >= 500

        else -> false
    }

    /**
     * Whether the device could not keep the file: no room, a read-only volume or a file that cannot
     * be opened.
     */
    fun storageFailed(error: Throwable): Boolean = generateSequence(error) { it.cause }
        .any {
            it is Cache.CacheException || it is FileNotFoundException ||
                STORAGE_ERRORS.any { code -> it.message?.contains(code) == true }
        }

    private val FULL_ERRORS = listOf("ENOSPC", "EDQUOT")

    private val STORAGE_ERRORS = FULL_ERRORS + "EROFS"

    /**
     * Whether the device has no room left, for a file or for the library. Every song behind the one
     * that met it would meet it too.
     */
    fun storageFull(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
        it is SQLiteFullException || FULL_ERRORS.any { code -> it.message?.contains(code) == true }
    }

    /**
     * Counts a failed try of the song [trackId]. Returns the wait in milliseconds before its next
     * try, or null when it has none left.
     */
    fun waitForAnother(trackId: String): Long? = failures.merge(trackId, 1, Int::plus)!!.takeIf {
        it < TRIES
    }?.let { it * WAIT_SECONDS * 1_000 }

    fun forget(trackId: String) {
        failures.remove(trackId)
    }
}
