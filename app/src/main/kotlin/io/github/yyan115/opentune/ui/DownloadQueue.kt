package io.github.yyan115.opentune.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.countString
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.DownloadTransfer
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.PartialDownload
import io.github.yyan115.opentune.downloadErrorText
import io.github.yyan115.opentune.downloadWaitingText
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * What the screens know of the queue of downloads. [waiting] counts the downloads that have not
 * finished, with the one that runs, and [failed] the ones that failed. [head] holds the first rows
 * of the queue. The page reads the other rows when they come near the screen, so that a queue of
 * thousands of songs is never read as a whole. [revision] changes with the stored queue. [read] is
 * false until the stored queue was read for the first time, and an empty queue says nothing before.
 */
data class DownloadQueueState(
    val waiting: Int = 0,
    val failed: Int = 0,
    val first: Download? = null,
    val head: List<Download> = emptyList(),
    val transfer: DownloadTransfer? = null,
    val revision: Long = 0,
    val read: Boolean = false,
    /** The download that shows why the queue stands still, which can lie behind the [first]. */
    val stalled: Download? = null
) {
    val size: Int get() = waiting + failed

    /** The queue of [downloads], for a caller that has all of them. */
    constructor(downloads: List<Download>, transfer: DownloadTransfer? = null) :
        this(
            downloads.count { !it.failed },
            downloads.count { it.failed },
            downloads.firstOrNull { !it.failed },
            downloads,
            transfer,
            read = true,
            stalled = downloads.firstOrNull { !it.failed && it.error != null }
        )

    fun transfers(download: Download): Boolean =
        !download.failed && transfer?.trackId == download.track.id

    companion object {
        /** How many rows [head] holds. */
        const val HEAD = 50

        /**
         * The stored queue of [app], and whether the song [playing] waits in it. Null when the
         * queue cannot be read, and the fault is written to the debug log. It is read off the main
         * thread.
         */
        @UnstableApi
        fun read(app: OpenTuneApp, revision: Long, playing: String?) =
            app.debugLog.readOrNull(Fault.LIBRARY_UNREADABLE, "queue of the downloads") {
                val list = app.downloads.list
                of(list, revision) to (playing != null && list.waits(playing))
            }

        /** The stored queue as [list] has it now. It must be read off the main thread. */
        fun of(list: DownloadList, revision: Long) = DownloadQueueState(
            list.waiting(),
            list.failed(),
            list.next(),
            list.rows(0, HEAD),
            revision = revision,
            read = true,
            stalled = list.stalled()
        )
    }
}

/**
 * How far a download came: its progress while it runs, and while it waits for its next try the
 * percentage that an earlier try reached, because the next try goes on from there.
 */
@UnstableApi
@Composable
private fun DownloadQueueState.percent(download: Download): Int = when {
    download.failed -> 0
    transfers(download) -> transfer?.percent ?: 0
    else -> PartialDownload.progress(LocalContext.current, download.track.id)
}

/**
 * The status of a download that waits, in the words that the card and the page of the queue share.
 * While another one runs, it waits for its turn and not for Wi-Fi. While the whole queue stands
 * still, one download says why.
 */
@Composable
private fun DownloadQueueState.waitingStatus(download: Download, onWifiOnly: Boolean): String =
    when {
        transfer != null -> stringResource(R.string.download_queued)
        download.error != null -> LocalContext.current.downloadWaitingText(download.error)
        onWifiOnly -> stringResource(R.string.download_queued_wifi)
        else -> stringResource(R.string.download_queued)
    }

/**
 * The card of the downloads in the list of what is on the device, and the one entry to the queue
 * from that list. It names the download that transfers or is next in line with its status, then the
 * number of downloads that wait behind it and the number that failed. When only failed downloads
 * are left, it names the queue. A tap opens the queue.
 */
@UnstableApi
@Composable
fun DownloadCard(queue: DownloadQueueState, onWifiOnly: Boolean, onClick: () -> Unit) {
    // The song that transfers, or else the one that says why the queue stands still, or else the
    // next one.
    val running = queue.transfer?.let { transfer ->
        queue.head.firstOrNull { it.track.id == transfer.trackId }
            ?: transfer.track?.let(::Download)
    }
    val first = running ?: queue.stalled ?: queue.first
    val percent = first?.let { queue.percent(it) } ?: 0
    val status = listOfNotNull(
        first?.let {
            if (queue.transfers(it)) {
                stringResource(R.string.download_current_status, percent)
            } else {
                queue.waitingStatus(it, onWifiOnly)
            }
        },
        (queue.waiting - 1).takeIf {
            it > 0
        }?.let { countString(R.plurals.downloads_waiting, it, it) },
        queue.failed.takeIf {
            it > 0
        }?.let { countString(R.plurals.downloads_failed, it, it) }
    ).joinToString(" · ")
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(
            horizontal = 24.dp,
            vertical = 8.dp
        ).testTag("download-card")
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(OpenTuneIcons.Download, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    TaggedTitle(
                        first?.track?.title ?: stringResource(R.string.downloads_queue_title),
                        first?.track?.explicit == true,
                        first?.track?.ai == true,
                        MaterialTheme.typography.titleSmall,
                        // The words of the app take two lines where one is too narrow for them.
                        maxLines = if (first == null) 2 else 1
                    )
                    Text(
                        status,
                        Modifier.padding(top = 3.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(OpenTuneIcons.ChevronRight, null)
            }
            // The bar belongs to a download. It shows while the download waits for its turn too, so
            // the card keeps its height when the transfer starts.
            if (first != null) {
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                    drawStopIndicator = {
                    }
                )
            }
        }
    }
}

/** The rows of the queue that are loaded: the ones from place [from] on. */
private class DownloadRows(val from: Int, val rows: List<Download>) {
    operator fun get(index: Int): Download? = rows.getOrNull(index - from)
}

private const val ROW_STEP = 50
private const val ROW_MARGIN = 100

/**
 * The rows near the screen. They are read again when the queue changes and when the list moves on,
 * always the same number of them.
 */
@Composable
private fun rememberDownloadRows(
    queue: DownloadQueueState,
    list: LazyListState,
    load: suspend (Int, Int) -> List<Download>
): DownloadRows {
    var loaded by remember { mutableStateOf(DownloadRows(0, queue.head)) }
    // A queue that fits into the first rows needs no other ones.
    if (queue.size <= queue.head.size) return DownloadRows(0, queue.head)
    LaunchedEffect(queue.revision) {
        snapshotFlow {
            list.firstVisibleItemIndex / ROW_STEP
        }.distinctUntilChanged().collect { step ->
            val from = maxOf(step * ROW_STEP - ROW_MARGIN, 0)
            loaded = DownloadRows(from, load(from, ROW_STEP + 2 * ROW_MARGIN))
        }
    }
    return loaded
}

/** The queue of downloads. Each download can be cancelled, and a failed one can be tried again. */
@UnstableApi
@Composable
fun DownloadQueuePage(state: AppState, vm: MainViewModel) {
    val context = LocalContext.current
    val queue = state.downloads
    val list = rememberLazyListState()
    val rows = rememberDownloadRows(queue, list, vm::downloadRows)
    LazyColumn(
        Modifier.fillMaxSize().testTag("download-queue"),
        state = list,
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        if (!queue.read) {
            loadingItem()
        } else if (queue.size == 0) {
            item {
                CenteredInFreeSpace(.6f) {
                    Text(
                        stringResource(R.string.downloads_queue_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        items(queue.size, key = { rows[it]?.track?.id ?: it }) { index ->
            // A row that is not read yet keeps the place of a row, so that the list does not move
            // when it arrives.
            val download = rows[index]
            val track = download?.track
            val transferring = download != null && queue.transfers(download)
            val percent = download?.let { queue.percent(it) } ?: 0
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(OpenTuneIcons.Download, null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        TaggedTitle(
                            track?.title.orEmpty(),
                            track?.explicit == true,
                            track?.ai == true,
                            MaterialTheme.typography.titleSmall
                        )
                        Text(
                            track?.artist.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            when {
                                download == null -> ""

                                transferring -> stringResource(R.string.download_progress, percent)

                                download.failed -> context.downloadErrorText(
                                    download.error
                                )

                                else -> queue.waitingStatus(
                                    download,
                                    state.settings.downloadOnWifi
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (download?.failed == true) {
                        TextButton(onClick = {
                            vm.download(download.track)
                        }) { Text(stringResource(R.string.action_retry)) }
                    } else {
                        IconButton(onClick = { track?.let(vm::cancelDownload) }) {
                            Icon(OpenTuneIcons.Close, stringResource(R.string.download_cancel))
                        }
                    }
                }
                // A download that waits for its next try keeps the bar of how far it came.
                if (transferring || percent > 0) {
                    LinearProgressIndicator(
                        progress = { percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        drawStopIndicator = {
                        }
                    )
                }
            }
        }
        // Only a failed download stays in the list, so this is the only case where there is
        // something to clear.
        if (queue.failed > 0) {
            item {
                TextButton(
                    onClick = vm::clearDownloadHistory,
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) { Text(stringResource(R.string.downloads_clear)) }
            }
        }
    }
}
