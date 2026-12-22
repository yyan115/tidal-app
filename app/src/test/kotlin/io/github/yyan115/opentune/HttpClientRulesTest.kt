package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.AppHttp
import io.github.yyan115.opentune.core.SourceText
import java.io.File
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The tables of faults of the network build their client from AppHttp. These rules make sure that
 * it is the client of the app: the app makes no client in another place, and it changes none of the
 * settings that decide how a request is sent.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class HttpClientRulesTest {
    private fun settings(client: OkHttpClient) = mapOf(
        "connect timeout" to client.connectTimeoutMillis,
        "read timeout" to client.readTimeoutMillis,
        "write timeout" to client.writeTimeoutMillis,
        "call timeout" to client.callTimeoutMillis,
        "ping interval" to client.pingIntervalMillis,
        "retry" to client.retryOnConnectionFailure,
        "fast fallback" to client.fastFallback,
        "redirects" to client.followRedirects,
        "redirects between http and https" to client.followSslRedirects,
        "protocols" to client.protocols,
        "connection specs" to client.connectionSpecs,
        "network interceptors" to client.networkInterceptors
    )

    @Test fun theClientOfTheAppHasTheSettingsThatTheTablesOfFaultsTry() {
        val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
        val tried = AppHttp.builder().build()
        assertEquals(settings(tried), settings(app.http))
        assertEquals(tried.interceptors, app.http.interceptors.take(tried.interceptors.size))
    }

    @Test fun onlyAppHttpMakesAClientFromNothing() {
        val makers = listOf("src/main/kotlin", "../core/src/main/kotlin").flatMap { folder ->
            File(folder).walkTopDown().filter { it.extension == "kt" }.toList()
        }.filter { file ->
            SourceText.find(
                SourceText.code(file.readText()),
                "OkHttpClient(?:\\s*\\.\\s*Builder)?"
            ).isNotEmpty()
        }.map { it.name }
        assertEquals(listOf("AppHttp.kt"), makers)
    }
}
