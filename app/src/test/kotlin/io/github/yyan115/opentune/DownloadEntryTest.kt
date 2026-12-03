package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.workDataOf
import io.github.yyan115.opentune.data.DownloadOrder
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.downloadEntry
import io.github.yyan115.opentune.ui.isTransferring
import io.github.yyan115.opentune.ui.trackIdOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** The list of what is on the device has one entry to the queue of downloads. These tests cover what the entry holds in every state of the queue. */
@UnstableApi
class DownloadEntryTest {
    private fun work(index: Int, state: WorkInfo.State, progress: Data = Data.EMPTY) =
        WorkInfo(UUID.randomUUID(), state, setOf("audio-download", "track:t$index", DownloadOrder.tag(100L + index)), Data.EMPTY, progress)

    private fun stateOf(vararg downloads: WorkInfo) = AppState(downloads = downloads.toList())

    @Test fun anEmptyQueueHasNoEntry() {
        assertNull(downloadEntry(stateOf()))
        assertNull(downloadEntry(stateOf(work(0, WorkInfo.State.SUCCEEDED), work(1, WorkInfo.State.CANCELLED))))
    }

    @Test fun everyMixOfTransferringWaitingAndFailedDownloadsHasOneEntryWithTheRightNumbers() {
        for (transferring in 0..1) for (waiting in 0..3) for (failed in 0..2) {
            var index = 0
            // The failed downloads are the oldest of the queue, so the entry has to look past them for the download it names.
            val downloads = List(failed) { work(index++, WorkInfo.State.FAILED) } + List(waiting) { work(index++, WorkInfo.State.ENQUEUED) } +
                List(transferring) { work(index++, WorkInfo.State.RUNNING, workDataOf("progress" to 40)) }
            val name = "$transferring transferring, $waiting waiting, $failed failed"
            val entry = downloadEntry(stateOf(*downloads.toTypedArray()))
            if (downloads.isEmpty()) { assertNull(name, entry); continue }
            checkNotNull(entry) { "$name: the queue has no entry" }
            assertEquals(name, failed, entry.failed)
            assertEquals(name, maxOf(transferring + waiting - 1, 0), entry.waiting)
            val first = when { transferring == 1 -> downloads.last().id; waiting > 0 -> downloads[failed].id; else -> null }
            assertEquals(name, first, entry.first?.id)
        }
    }

    @Test fun aDownloadThatWaitsForItsTurnIsNotTheOneThatTransfers() {
        val waiting = work(0, WorkInfo.State.RUNNING, workDataOf(DownloadWorker.WAITING to true))
        val transferring = work(1, WorkInfo.State.RUNNING, workDataOf("progress" to 40))
        val entry = checkNotNull(downloadEntry(stateOf(waiting, transferring, work(2, WorkInfo.State.ENQUEUED))))
        assertEquals(transferring.id, entry.first?.id)
        assertEquals(2, entry.waiting)
    }

    @Test fun whileNothingTransfersTheEntryNamesTheNextDownloadInLine() {
        val next = work(0, WorkInfo.State.RUNNING, workDataOf(DownloadWorker.WAITING to true))
        val entry = checkNotNull(downloadEntry(stateOf(work(1, WorkInfo.State.ENQUEUED), next)))
        assertEquals(next.id, entry.first?.id)
        assertEquals(1, entry.waiting)
    }

    @Test fun aDownloadThatJustStartedTransfersAtZeroPercent() {
        val started = work(3, WorkInfo.State.RUNNING)
        assertTrue(isTransferring(started))
        assertEquals(started.id, downloadEntry(stateOf(started))?.first?.id)
    }

    @Test fun theTrackOfADownloadIsReadFromItsTag() {
        assertEquals("t7", trackIdOf(work(7, WorkInfo.State.RUNNING)))
    }
}
