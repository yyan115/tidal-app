package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource

/** The answer of a busy server that sends the parts of a song, as the player reports it. */
@UnstableApi
fun busyAnswer(vararg headers: Pair<String, String>) = HttpDataSource.InvalidResponseCodeException(
    503,
    null,
    null,
    headers.associate { (name, value) -> name to listOf(value) },
    DataSpec(Uri.parse("https://audio.example/1.mp4")),
    ByteArray(0)
)
