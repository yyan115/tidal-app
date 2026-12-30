package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.LogCleaner
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Writes the requests of the app into the debug log. A request to the service of TIDAL is written
 * with its path, the answer and the time that it took. Any other request, such as one for a cover
 * or for audio, is written only when it fails, and with its host alone, see [LogCleaner.server].
 * Parameters are never written: they hold the country of the account and what the listener
 * searched.
 */
class RequestLog(
    private val log: () -> DebugLog,
    private val service: (HttpUrl) -> Boolean = ::isTidalService
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val known = service(url)
        val started = System.nanoTime()
        fun took() = (System.nanoTime() - started) / 1_000_000
        try {
            val response = chain.proceed(request)
            if (known) {
                log().add(
                    DebugLog.Category.TIDAL,
                    "${request.method} ${shape(url)} answered ${response.code} in ${took()} ms" +
                        response.header("Retry-After")?.let { ", wait $it s" }.orEmpty()
                )
            } else if (response.code >= 400) {
                log().add(
                    DebugLog.Category.NET,
                    "${LogCleaner.server(url.host)} answered ${response.code}"
                )
            }
            return response
        } catch (error: IOException) {
            // OkHttp ends a call that took its whole time by canceling it, and that is a failure.
            // The clock of this interceptor starts a moment after the one of the call.
            val limit = chain.call().timeout().timeoutNanos()
            val ranOut = limit > 0 && System.nanoTime() - started >= limit - limit / 10
            // A request that the app gave up, such as one for a screen that was left, is not a
            // failure.
            if (ranOut || !chain.call().isCanceled()) {
                log().add(
                    if (known) DebugLog.Category.TIDAL else DebugLog.Category.NET,
                    "${request.method} ${if (known) {
                        shape(url)
                    } else {
                        LogCleaner.server(url.host)
                    }} failed after ${took()} ms: " +
                        "${error.javaClass.simpleName}${error.message?.let { " ($it)" }.orEmpty()}"
                )
            }
            throw error
        }
    }

    companion object {
        fun isTidalService(url: HttpUrl) =
            url.host == "api.tidal.com" || url.host == "auth.tidal.com" ||
                url.host == "openapi.tidal.com"

        private val identifier =
            Regex("[0-9]+|[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|trn:.*|(?=.*[0-9])[A-Za-z0-9_-]{16,}")

        /**
         * The path of a request with every identifier replaced, such as
         * /v1/users/{id}/favorites/tracks.
         */
        fun shape(url: HttpUrl): String = "/" + shape(url.pathSegments)

        /** The key of a page of TIDAL in the same form, without what stands after its path. */
        fun shape(page: String): String = shape(page.substringBefore('?').split('/'))

        private fun shape(segments: List<String>) =
            segments.joinToString("/") { if (identifier.matches(it)) "{id}" else it }
    }
}
