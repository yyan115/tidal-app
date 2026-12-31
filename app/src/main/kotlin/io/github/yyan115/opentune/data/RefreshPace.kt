package io.github.yyan115.opentune.data

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps a list up to date that is read again as a whole. Reading it takes longer the longer it is,
 * and a queue of downloads or a scan changes it every moment for hours. So the wait before the next
 * reading follows from the time that the last one took, and the readings take a small share of the
 * time whatever the length of the list.
 */
object RefreshPace {
    /** Changes that come together, such as the files of a scan, are read together. */
    const val GATHER_MS = 200L
    private const val SHARE = 10
    private const val MAX_WAIT_MS = 5_000L

    /**
     * The wait after a reading that took [tookMs], so that the readings take a tenth of the time. A
     * change never waits longer than [MAX_WAIT_MS].
     */
    fun waitAfter(tookMs: Long): Long = (tookMs * (SHARE - 1)).coerceIn(0, MAX_WAIT_MS)

    /**
     * Calls [refresh] after the changes of [changes]. The last change is always followed by a call.
     * A message in [hurry] ends the wait after a reading early. While [shown] is false nobody
     * looks, so the call waits until it is true.
     */
    suspend fun follow(
        changes: Flow<*>,
        hurry: ReceiveChannel<Unit>? = null,
        shown: Flow<Boolean> = flowOf(true),
        now: () -> Long = android.os.SystemClock::elapsedRealtime,
        wait: suspend (Long) -> Unit = { delay(it) },
        refresh: suspend () -> Unit
    ) = changes.conflate().collect {
        wait(GATHER_MS)
        val _ = shown.first { it }
        val started = now()
        refresh()
        val rest = waitAfter(now() - started)
        if (hurry == null) {
            wait(rest)
        } else {
            val _ = withTimeoutOrNull(rest) { hurry.receive() }
        }
    }
}
