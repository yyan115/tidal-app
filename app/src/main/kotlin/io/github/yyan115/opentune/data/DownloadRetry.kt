package io.github.yyan115.opentune.data

import android.database.sqlite.SQLiteFullException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.causes
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** The segments of a song arrived and cannot become one file. */
class UnusableSegmentsException(cause: Throwable) : Exception(cause.message, cause)

/**
 * Which downloads that broke off are run again, and how often. A lost connection and a service that
 * is busy or down pass by. The tries are counted while the app runs, so a download has its full
 * number of tries again after the app was closed.
 */
@UnstableApi
object DownloadRetry {
    /** The tries of one download before it counts as failed. */
    const val TRIES = 5

    /** The time of the wait before the next try. It grows by this much with every try. */
    const val WAIT_SECONDS = 10L

    private val failures = ConcurrentHashMap<String, Int>()

    /** Whether [error] can be gone at the next try. */
    fun passes(error: Throwable): Boolean = when (error) {
        is DownloadFolderUnavailableException, is FileNotFoundException -> false

        // An error of the storage of the device stays: the next try would fetch the song again and
        // stop at the same place.
        is IOException -> !storageFailed(error)

        // StreamManifest refuses an answer that the app cannot use with the status of a server
        // error. The server is not at fault, and the next try gets the same answer.
        is ServiceException ->
            error.problem !in UNUSABLE &&
                (error.status == 408 || error.status == 429 || error.status >= 500)

        else -> false
    }

    /** The refusals of StreamManifest. */
    private val UNUSABLE = setOf(Problem.STREAM_INVALID, Problem.STREAM_UNSUPPORTED)

    /**
     * What TIDAL answers for a song that it does not give, and for every song once the subscription
     * or the way of the sign-in does not allow them any more.
     */
    private val REFUSALS = setOf(
        Problem.SESSION_EXPIRED,
        Problem.SESSION_NOT_RENEWED,
        Problem.HTTP_FORBIDDEN,
        Problem.LOSSY_AUDIO,
        Problem.PREVIEW_ONLY
    )

    /** Whether [error] is a clear answer of TIDAL that can be about the account as well. */
    fun refused(error: Throwable): Boolean =
        error is ServiceException && !error.needsSignIn && error.problem in REFUSALS

    /** Whether no song can arrive after [error] until the listener signs in. */
    fun needsSignIn(error: Throwable): Boolean = error is ServiceException && error.needsSignIn

    /**
     * Whether the device could not keep the file: no room, a read-only volume or a file that cannot
     * be opened.
     */
    fun storageFailed(error: Throwable): Boolean = error.causes.any {
        it is Cache.CacheException || it is FileNotFoundException ||
            STORAGE_ERRORS.any { code -> it.message?.contains(code) == true }
    }

    private val FULL_ERRORS = listOf("ENOSPC", "EDQUOT")

    private const val READ_ONLY = "EROFS"

    private val STORAGE_ERRORS = FULL_ERRORS + READ_ONLY

    /** Whether the device has no room left, for a file or for the library. */
    fun storageFull(error: Throwable): Boolean = error.causes.any {
        it is SQLiteFullException || FULL_ERRORS.any { code -> it.message?.contains(code) == true }
    }

    /**
     * Whether the storage takes nothing now, because it is full or lets nobody write. Every song
     * behind the one that met it would meet it too.
     */
    fun storageRefuses(error: Throwable): Boolean =
        storageFull(error) || error.causes.any { it.message?.contains(READ_ONLY) == true }

    /**
     * Counts a failed try of the song [trackId]. Returns the wait in milliseconds before its next
     * try, or null when it has none left. [asked] is the wait that the server asked for, and
     * [RetryBackoff.wait] says how it counts and what the random part is.
     */
    fun waitForAnother(
        trackId: String,
        asked: Long? = null,
        random: Random = Random.Default
    ): Long? = failures.merge(trackId, 1, Int::plus)!!.takeIf { it < TRIES }?.let {
        RetryBackoff.wait(it * WAIT_SECONDS * 1_000, asked, random)
    }

    fun forget(trackId: String) {
        failures.remove(trackId)
    }

    /** Every song has its full number of tries again, because TIDAL gives songs. */
    fun forgetAll() = failures.clear()
}
