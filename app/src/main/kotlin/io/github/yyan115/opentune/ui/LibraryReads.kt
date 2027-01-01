package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.data.Fault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What a screen shows of the library, or [otherwise] when the library cannot be read, which
 * [failed] tells the listener.
 */
@UnstableApi
internal suspend fun <T> OpenTuneApp.screenRead(
    what: String,
    otherwise: T,
    failed: () -> Unit,
    read: () -> T
): T = withContext(Dispatchers.IO) {
    debugLog.readOrNull(Fault.LIBRARY_UNREADABLE, what, read) ?: otherwise.also { failed() }
}

/** The wait before the first new reading. Each one after it waits twice as long. */
private const val FIRST_WAIT_MS = 2_000L

/** The longest wait between two readings of a library that cannot be read. */
private const val LONGEST_WAIT_MS = 30_000L

/**
 * Has the lists and the queue of the downloads read again after a reading that failed. The library
 * tells only of its changes, so nothing else would ask, and the lists would stay as they were,
 * which is empty at a start. [say] tells the listener once, until a reading of the lists works.
 * It is used on the main thread.
 */
@UnstableApi
internal class ReadAgain(
    private val app: OpenTuneApp,
    private val scope: CoroutineScope,
    private val say: () -> Unit
) {
    private var wait = FIRST_WAIT_MS
    private var said = false
    private var next: Job? = null

    /** The lists could not be read. A damaged library has a message of its own. */
    fun listsFailed() {
        if (!said && !app.library.waits) {
            said = true
            say()
        }
        later()
    }

    /** Has them read again after a while. */
    fun later() {
        if (next?.isActive == true) return
        next = scope.launch {
            delay(wait)
            wait = (wait * 2).coerceAtMost(LONGEST_WAIT_MS)
            app.library.askForReading()
            app.downloads.list.announce()
        }
    }

    fun worked() {
        said = false
        wait = FIRST_WAIT_MS
    }
}
