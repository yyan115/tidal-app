package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.PartInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.PartialDownload
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A download that is cancelled leaves nothing behind. When the app is stopped before the turn of a
 * cancelled song ends, what its tries kept stays on the device until the next run starts.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadKeptPartsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val song = Track("2500301", "Kept Song", "Kept Artist")
    private val other = Track("2500302", "Other Song", "Kept Artist")
    private val wifiOnly get() = app.settings.state.value.downloadOnWifi

    @IgnorableReturnValue
    private fun queued(track: Track) = app.downloads.list.add(listOf(Download(track)))

    // The app looks for waiting downloads on a thread of its own when it starts, and it can see the
    // ones of the test. The jobs of this WorkManager wait for a network that never comes.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    private fun keep(track: Track): PartialDownload {
        val kept = PartialDownload(app, track.id)
        kept.part.writeText("half of a song")
        kept.describePart(PartInfo("LOSSLESS", 1_000))
        PartialDownload.keepProgress(app, track.id, 40)
        return kept
    }

    // Fixes: Parts of a cancelled download left on the device after the app was stopped
    @Test fun theKeptPartsOfASongThatIsNotInTheQueueAreRemovedWhenARunStarts() {
        // The song was cancelled, and the app was stopped before its turn ended.
        val cancelled = keep(other)
        app.downloads.end(app.downloads.begin(wifiOnly))
        assertFalse("The part of the cancelled song is gone", cancelled.part.exists())
        assertFalse(other.id in PartialDownload.kept(app))
    }

    // Fixes: Parts of a cancelled download left on the device after the app was stopped
    @Test fun aStreamDescriptionThatWasCutGoesWithItsSong() {
        // The app was stopped while it wrote the description of the stream, and the song was
        // cancelled after the next start.
        queued(other)
        PartialDownload.keepProgress(app, other.id, 0)
        val cut = File(app.sources.offlineFile(other.id).path + ".tmp")
        cut.writeText("{\"requested\":\"LOSS")
        app.downloads.cancel(other.id)
        assertFalse("The cut description is gone", cut.exists())
    }

    @Test fun theKeptPartsOfASongThatWaitsStayForItsNextTry() {
        // The song is in the queue before it keeps anything, as in the app.
        queued(song)
        val waiting = keep(song)
        app.downloads.end(app.downloads.begin(wifiOnly))
        assertTrue(waiting.part.exists())
        assertEquals(40, PartialDownload.progress(app, song.id))
    }
}
