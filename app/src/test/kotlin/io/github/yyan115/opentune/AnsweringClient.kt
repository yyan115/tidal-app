package io.github.yyan115.opentune

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * A client whose requests [interceptor] answers. A test that builds one for every step of a long
 * table takes it from here: a client of OkHttp reads the certificates of the computer when it is
 * made, and this one has them from the first client.
 */
internal fun answeringClient(interceptor: Interceptor): OkHttpClient = first.newBuilder()
    .dispatcher(Dispatcher())
    .connectionPool(ConnectionPool())
    .addInterceptor(interceptor)
    .build()

private val first by lazy { OkHttpClient() }
