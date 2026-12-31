package io.github.yyan115.opentune

import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Waits until every scan and every read of a file that the folders have begun has ended, one that
 * was cancelled included.
 */
internal fun OpenTuneApp.waitForTheFolders() = runBlocking {
    withTimeout(30_000) {
        folders.scope.coroutineContext.job.children.toList().forEach { it.join() }
    }
}
