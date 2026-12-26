package io.github.yyan115.opentune.core

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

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
