package io.github.yyan115.opentune

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.data.UnsavedFiles
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource

private const val HEARD_MILLIS = 20_000L

/**
 * Starts a test with an empty queue of downloads and no job that works through it, and leaves both
 * that way. The test starts on a network that stays, because Android can stop a job when a network
 * goes, see [SettledNetwork]. The notes of files that a test adds without a song go with it.
 *
 * A test that runs a job of its own changes the offline mode, the rule for the network and the
 * folder of the downloads with [changeSettings]. The queue hears such a change on a thread of its
 * own, and queues a job when a song waits at that moment. So a test that added its song before the
 * queue had heard the change had a second job beside its own, which could take the song.
 */
@UnstableApi
class EmptyDownloadQueue : ExternalResource() {
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    private var notes = emptyList<UnsavedFiles.Entry>()

    // What the queue listened to before the first change of a test.
    private var found: Settings? = null

    override fun before() {
        SettledNetwork.await()
        notes = app.downloads.unsaved.entries()
        clear()
    }

    override fun after() {
        app.downloads.waitScale = 1.0
        inTurn(
            ::clear,
            ::putBackTheSettings,
            { (app.downloads.unsaved.entries() - notes).forEach(app.downloads.unsaved::saved) }
        )
    }

    // Put back here, so that the queue is done with the change before the next test.
    private fun putBackTheSettings() {
        found?.let { first ->
            changeSettings {
                it.copy(
                    offline = first.offline,
                    downloadOnWifi = first.downloadOnWifi,
                    downloadFolder = first.downloadFolder
                )
            }
        }
    }

    /**
     * Changes the settings and returns when the queue has heard the change. A queue that hears a
     * change ends the wait of a song before its next try, after it has queued what it queues, so
     * this waits as such a song does. No job may run while it is called.
     */
    fun changeSettings(change: (Settings) -> Settings) {
        val previous = app.settings.state.value
        if (found == null) found = previous
        val scale = app.downloads.waitScale
        app.downloads.waitScale = 1.0
        try {
            // A change that was heard earlier can have left its end of a wait behind.
            runBlocking { app.downloads.pause(1) }
            app.settings.update(change)
            if (app.settings.state.value.ofTheQueue() == previous.ofTheQueue()) return
            val asked = SystemClock.elapsedRealtime()
            runBlocking { app.downloads.pause(HEARD_MILLIS) }
            assertTrue(
                "The queue did not hear the change of the settings",
                SystemClock.elapsedRealtime() - asked < HEARD_MILLIS
            )
        } finally {
            app.downloads.waitScale = scale
        }
    }

    private fun Settings.ofTheQueue() = Triple(offline, downloadOnWifi, downloadFolder)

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
