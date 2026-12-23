package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import io.github.yyan115.opentune.core.RetryAfter
import io.github.yyan115.opentune.core.askedWait
import io.github.yyan115.opentune.core.causes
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
