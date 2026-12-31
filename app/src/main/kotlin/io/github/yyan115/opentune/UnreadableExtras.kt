package io.github.yyan115.opentune

import android.content.Intent
import android.os.Bundle

/**
 * Another app can send an extra of a class that this app does not have. Before Android 13 the first
 * read of one extra reads all of them and throws, so such extras are dropped before anything reads
 * one. Every component that another app can reach calls this first.
 */
internal fun Intent.dropUnreadableExtras() {
    try {
        val _ = hasExtra("")
    } catch (error: RuntimeException) {
        //noinspection SilentCatch: the extras belong to another app and none of them can be read
        replaceExtras(null as Bundle?)
    }
}
