package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import io.github.yyan115.opentune.data.Downloads
import org.junit.rules.ExternalResource

/**
 * Starts a test with an empty queue of downloads and no job that works through it, and leaves both
 * that way. The test starts on a network that stays, because Android can stop a job when a network
 * goes, see [SettledNetwork].
 */
@UnstableApi
class EmptyDownloadQueue : ExternalResource() {
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    override fun before() {
        SettledNetwork.await()
        clear()
    }

    override fun after() {
        app.downloads.waitScale = 1.0
        clear()
    }

    fun clear() {
        app.downloads.cancelAll()
        app.downloads.list.removeFailed()
        // The song that runs ends by itself and removes what it wrote. A job that is stopped at the
        // moment in which the file of its song is whole leaves that file in the music folder, so
        // the job is stopped after that.
        waitForTheSong()
        WorkManager.getInstance(app).cancelUniqueWork(Downloads.WORK).result.get()
        waitForTheSong()
    }

    private fun waitForTheSong() {
        val end = System.currentTimeMillis() + 10_000
        while (app.downloads.transfer.value != null && System.currentTimeMillis() < end) {
            Thread.sleep(20)
        }
    }
}
