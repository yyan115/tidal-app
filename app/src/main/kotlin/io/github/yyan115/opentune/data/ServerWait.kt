package io.github.yyan115.opentune.data

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import io.github.yyan115.opentune.core.RetryAfter
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.askedWait
import io.github.yyan115.opentune.core.causes
import java.util.WeakHashMap
import okhttp3.Headers

/**
 * The wait in milliseconds that a server asked for with the answer behind [error], or null. The
 * player reads its songs itself and keeps the headers of an answer in an exception of its own.
 */
@UnstableApi
fun serverWait(error: Throwable): Long? = error.askedWait
    ?: error.causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        ?.let { RetryAfter.millis(headersOf(it.headerFields)) }

private fun headersOf(fields: Map<String, List<String>>): Headers = Headers.Builder().apply {
    for ((name, values) in fields) values.forEach { addUnsafeNonAscii(name, it) }
}.build()

/**
 * Knows when the wait that a server asked for with a failure is over. The player reports a failure
 * long after the answer: it asks for the next song while another one plays, and a stream plays on
 * from its buffer. A wait that began at the report would hold back a song that the server would
 * send again already. [now] is a clock in milliseconds that goes on while the phone sleeps.
 */
@UnstableApi
class ServerWaits(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val ends = WeakHashMap<Throwable, Long>()

    /** A request just failed with [error], so the wait that its answer names begins. */
    @Synchronized
    fun heard(error: Throwable) {
        if (error.causes.any(ends::containsKey)) return
        val wait = serverWait(error) ?: return
        ends[error] = now() + wait.coerceAtMost(RetryBackoff.LONGEST_ASKED_MS)
    }

    /**
     * What is left of the wait in milliseconds, or null when the server named none or it is over.
     * The wait of a failure that was not [heard] of before begins here.
     */
    @Synchronized
    fun left(error: Throwable): Long? {
        heard(error)
        val end = error.causes.firstNotNullOfOrNull(ends::get) ?: return null
        return (end - now()).takeIf { it > 0 }
    }
}
