package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.UnsavedFiles
import java.util.concurrent.TimeUnit
import org.junit.rules.ExternalResource

/**
 * Starts a test with an empty queue of downloads and no job that works through it, and leaves both
 * that way. The test starts on a network that stays, because Android can stop a job when a network
 * goes, see [SettledNetwork]. The notes of files that a test adds without a song go with it.
 */
@UnstableApi
class EmptyDownloadQueue : ExternalResource() {
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    private var notes = emptyList<UnsavedFiles.Entry>()

    override fun before() {
        SettledNetwork.await()
        notes = app.downloads.unsaved.entries()
        clear()
    }

    override fun after() {
        app.downloads.waitScale = 1.0
        clear()
        (app.downloads.unsaved.entries() - notes).forEach(app.downloads.unsaved::saved)
    }

    fun clear() {
        app.downloads.cancelAll()
        app.downloads.list.removeFailed()
        // A rule has no time limit of its own, and one that waits for ever stops the whole run.
        WorkManager.getInstance(app).cancelUniqueWork(Downloads.WORK).result
            .get(20, TimeUnit.SECONDS)
        // A job that was stopped in the middle of a song ends on its own thread.
        val end = System.currentTimeMillis() + 10_000
        while (app.downloads.transfer.value != null && System.currentTimeMillis() < end) {
            Thread.sleep(20)
        }
    }
}
