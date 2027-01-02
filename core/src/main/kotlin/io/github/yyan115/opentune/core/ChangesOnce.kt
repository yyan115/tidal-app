package io.github.yyan115.opentune.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.Request

/**
 * A change was sent and its answer did not arrive, so the server may have made it or not. A change
 * that was never sent, because no connection could be made, ends with another IOException.
 */
class AnswerLostException(cause: IOException) : IOException(cause.message, cause) {
    companion object {
        /** Whether [error] is a lost answer or was caused by one, such as a call that timed out. */
        fun isIn(error: Throwable): Boolean = error.causes.any { it is AnswerLostException }
    }
}

/**
 * Sends a request that changes something to its server once, whatever the connection does.
 *
 * OkHttp sends a request again by itself when the connection breaks before the answer came: again
 * when the connection was used before, and again for every other address of the server. TIDAL has
 * four addresses, so one tap could create five playlists. The server may have made the change
 * before the connection broke, and only the listener can decide to ask for it again. Section 9.2.2
 * of RFC 9110 asks this of a client, and the SDK of TIDAL for Android sends no change again either.
 * A request that only reads keeps the repeats of OkHttp.
 */
internal object ChangesOnce {
    private val READS = setOf("GET", "HEAD")

    /** The path of a song that is added to the saved songs or removed from them. */
    private val SAVED_SONG = Regex(""".*/users/[^/]+/favorites/tracks(/[^/]+)?""")

    private fun changes(request: Request) = request.method !in READS

    /**
     * Turns the repeats off for a change and gives it a connection of its own. A server closes a
     * connection that has waited for some time, and a request that is sent on it then is lost
     * before it arrives, which is the case that the repeats are made for. A new connection has
     * worked a moment before. Addresses that do not answer are still passed over, because nothing
     * was sent to them. The connection closes after its answer: OkHttp 5.4 returns it to the pool
     * of the client and not to the pool that is given here.
     *
     * A saved song is sent once as well, over a connection that [savesASong] tells a client to
     * share between saved songs that follow each other.
     */
    val sending = Interceptor { chain ->
        val request = chain.request()
        when {
            !changes(request) -> chain.proceed(request)

            savesASong(request) -> chain.withRetryOnConnectionFailure(false).proceed(request)

            else -> chain.withRetryOnConnectionFailure(false)
                .withConnectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                .proceed(request.newBuilder().header("Connection", "close").build())
        }
    }

    /** Whether [request] adds a song to the saved songs or removes one. */
    fun savesASong(request: Request) =
        changes(request) && SAVED_SONG.matches(request.url.encodedPath)

    /**
     * Runs on the connection that a request is sent on, so a failure here is a lost answer.
     *
     * OkHttp sends a request again when it is answered with the status 503 and Retry-After: 0. The
     * status can come from a server in front of the one that makes the change, so it does not say
     * that nothing was changed. Without the header the status reaches the caller.
     */
    val answered = Interceptor { chain ->
        val request = chain.request()
        if (!changes(request)) return@Interceptor chain.proceed(request)
        val response = try {
            chain.proceed(request)
        } catch (error: IOException) {
            throw AnswerLostException(error)
        }
        if (response.code == 503 && response.header("Retry-After")?.trim()?.toIntOrNull() == 0) {
            response.newBuilder().removeHeader("Retry-After").build()
        } else {
            response
        }
    }
}
