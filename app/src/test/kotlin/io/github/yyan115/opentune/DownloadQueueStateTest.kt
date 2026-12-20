package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadTransfer
import io.github.yyan115.opentune.ui.DownloadQueueState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of what is on the device has one entry to the queue of downloads. These tests cover what the screens know in every state of the queue. */
@UnstableApi
class DownloadQueueStateTest {
    private fun download(index: Int, failed: Boolean = false) = Download(
        Track("t$index", "Song $index", "Artist"),
        failed,
        if (failed) "interrupted" else null
    )

    @Test fun anEmptyQueueHasNothingToShow() {
        val queue = DownloadQueueState(emptyList())
        assertEquals(0, queue.size)
        assertNull(queue.first)
    }

    @Test fun everyMixOfTransferringWaitingAndFailedDownloadsHasTheRightNumbers() {
        for (transferring in 0..1) {
            for (waiting in 0..3) {
                for (failed in 0..2) {
                    // The failed downloads are the oldest of the queue, so the queue has to look past them for the download it names.
                    val downloads =
                        List(failed) { download(it, failed = true) } +
                            List(transferring + waiting) { download(failed + it) }
                    val name = "$transferring transferring, $waiting waiting, $failed failed"
                    val queue = DownloadQueueState(
                        downloads,
                        if (transferring ==
                            1
                        ) {
                            DownloadTransfer("t$failed", 40)
                        } else {
                            null
                        }
                    )
                    assertEquals(name, transferring + waiting, queue.waiting)
                    assertEquals(name, failed, queue.failed)
                    assertEquals(name, downloads.size, queue.size)
                    assertEquals(name, downloads.getOrNull(failed), queue.first)
                    assertEquals(name, transferring, downloads.count(queue::transfers))
                }
            }
        }
    }

    @Test fun aFailedDownloadNeverTransfers() {
        // The same song can run again while its failed entry is still shown for a moment.
        assertFalse(
            DownloadQueueState(
                listOf(download(1, failed = true)),
                DownloadTransfer("t1", 10)
            ).transfers(download(1, failed = true))
        )
        assertTrue(
            DownloadQueueState(
                listOf(download(1)),
                DownloadTransfer("t1", 10)
            ).transfers(download(1))
        )
    }
}
