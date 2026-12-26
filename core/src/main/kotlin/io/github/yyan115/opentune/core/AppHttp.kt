package io.github.yyan115.opentune.core

import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The settings of the HTTP client of the app. The app adds its log and its offline mode to the
 * client, and the tables of faults of the network build their clients from here too, so that they
 * try the settings that listeners run. No other place of the app makes a client from nothing.
 */
object AppHttp {
    const val CONNECT_TIMEOUT_SECONDS = 20L

    /** How long a call waits for the next bytes of an answer. */
    const val READ_TIMEOUT_SECONDS = 45L

    fun builder(): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addInterceptor(ChangesOnce.sending)
        .addNetworkInterceptor(ChangesOnce.answered)
}

/**
 * A call that ends when it takes longer than [limitMillis] in all, from its request to the last
 * byte of its answer. The timeout of a read counts each read alone, so an answer that arrives a
 * sign at a time never ends without it. The other calls of the client keep their time.
 */
internal fun OkHttpClient.newCall(request: Request, limitMillis: Long): Call =
    newCall(request).apply { timeout().timeout(limitMillis, TimeUnit.MILLISECONDS) }
