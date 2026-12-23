package io.github.yyan115.opentune.core

import java.io.IOException
import kotlin.random.Random
import okhttp3.Headers

/** A failure that knows how long the server asked to be left alone, in milliseconds. */
interface AskedWait {
    val askedWaitMs: Long?
}

/** The wait that the server asked for with the answer behind this failure, or null. */
val Throwable.askedWait: Long? get() = causes.firstNotNullOfOrNull {
    (it as? AskedWait)?.askedWaitMs
}

/** A server that answered with an error which the app takes for a lost connection. */
class BusyServerException(message: String, override val askedWaitMs: Long?) :
    IOException(message),
    AskedWait

/** Reads the header Retry-After of an answer (RFC 9110, section 10.2.3). */
object RetryAfter {
    /**
     * The wait in milliseconds, or null when the server named none that is still to come. The
     * header holds a number of seconds or a date. A date is compared with the date of the answer,
     * because the clock of a phone can be wrong, and with [now] when the answer has none.
     */
    fun millis(headers: Headers, now: Long = System.currentTimeMillis()): Long? {
        val value = headers[NAME]?.trim() ?: return null
        val wait = if (value.isNotEmpty() && value.all { it in '0'..'9' }) {
            // A number with more digits than a Long holds is a very long wait.
            (value.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(MOST_SECONDS) * 1_000
        } else {
            headers.getDate(NAME)?.let { it.time - (headers.getDate("Date")?.time ?: now) }
        }
        return wait?.takeIf { it > 0 }
    }

    private const val NAME = "Retry-After"

    /** A year. No wait of the app comes near it, and it keeps the milliseconds within a Long. */
    private const val MOST_SECONDS = 31_536_000L
}

/**
 * Keeps requests back while a server wants to be left alone. It is for requests that have no try of
 * their own to wait for, such as the upload of listens, which comes with the next song. [now] is a
 * clock in milliseconds.
 */
class ServerPause(private val now: () -> Long, private val random: Random = Random.Default) {
    @Volatile private var until = Long.MIN_VALUE

    /** Whether the server can be asked again. */
    val over: Boolean get() = now() >= until

    /** Takes over the wait that the server named with [failure]. Without one nothing changes. */
    fun startAfter(failure: Throwable) {
        val asked = failure.askedWait ?: return
        until = now() + RetryBackoff.wait(SPREAD_MS, asked, random)
    }

    private companion object {
        const val SPREAD_MS = 10_000L
    }
}
