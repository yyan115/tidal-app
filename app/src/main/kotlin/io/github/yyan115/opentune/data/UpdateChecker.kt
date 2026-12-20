package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.ReleaseNotice
import io.github.yyan115.opentune.core.UpdateCheck
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Asks GitHub for the releases of the app and reports the newest one when it is later than the
 * installed version. A check that gets no usable answer goes to [failed] with what is known of it.
 */
class UpdateChecker(
    private val http: OkHttpClient,
    private val failed: (String, Throwable?) -> Unit,
    private val address: String =
        "https://api.github.com/repos/yyan115/tidal-app/releases?per_page=10"
) {
    /** The newer release, or null when the app is up to date or the answer could not be read. */
    suspend fun newer(current: String): ReleaseNotice? = withContext(Dispatchers.IO) {
        //noinspection SilentRunCatching: failed writes the failure to the debug log
        runCatching {
            val request = Request.Builder().url(address).header(
                "Accept",
                "application/vnd.github+json"
            ).header("User-Agent", "OpenTune").build()
            http.newBuilder().callTimeout(
                10,
                TimeUnit.SECONDS
            ).build().newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    failed("HTTP ${response.code}", null)
                    return@use null
                }
                UpdateCheck.newest(response.body.string())?.takeIf {
                    UpdateCheck.isNewer(current, it.version)
                }
            }
        }.onFailure {
            if (it is CancellationException) throw it else failed("no answer", it)
        }.getOrNull()
    }
}
