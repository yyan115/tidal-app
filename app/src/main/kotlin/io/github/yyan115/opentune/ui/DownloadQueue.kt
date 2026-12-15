package io.github.yyan115.opentune.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.work.WorkInfo
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadOrder
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.downloadErrorText

/** The downloads that are in the queue: the ones that run or wait, and the ones that failed. */
fun queuedDownloads(state: AppState): List<WorkInfo> = state.downloads.filter { !it.state.isFinished || it.state == WorkInfo.State.FAILED }
    .sortedBy { DownloadOrder.orderOf(it.tags) ?: Long.MAX_VALUE }

/** Whether a download of the queue transfers data now. Downloads take turns, so a download that Android runs may still wait for its turn. */
@UnstableApi
fun isTransferring(work: WorkInfo): Boolean = work.state == WorkInfo.State.RUNNING && !work.progress.getBoolean(DownloadWorker.WAITING, false)

/** The id of the track of a download. */
fun trackIdOf(work: WorkInfo): String? = work.tags.firstOrNull { it.startsWith("track:") }?.removePrefix("track:")

/**
 * How far a download came: its progress while it runs, and while it waits for its next try the percentage that an earlier try reached, because
 * the next try goes on from there.
 */
@UnstableApi
@Composable
fun downloadPercent(work: WorkInfo): Int {
    val context = LocalContext.current
    val running = work.progress.getInt("progress", -1)
    if (running >= 0) return running
    if (work.state.isFinished) return 0
    return trackIdOf(work)?.let { io.github.yyan115.opentune.data.PartialDownload.progress(context, it) } ?: 0
}

/**
 * What the card of the downloads shows in the list of what is on the device. [first] is the download that transfers now or, while
 * none transfers, the next one in line. It is null when only failed downloads are left. [waiting] counts the other downloads that
 * have not finished, and [failed] the downloads that failed.
 */
class DownloadEntry(val first: WorkInfo?, val waiting: Int, val failed: Int)

/** The entry of the queue in the list of what is on the device, or null while the queue is empty. */
@UnstableApi
fun downloadEntry(state: AppState): DownloadEntry? {
    val queue = queuedDownloads(state)
    val open = queue.filter { !it.state.isFinished }
    val first = open.firstOrNull(::isTransferring) ?: open.firstOrNull()
    return if (queue.isEmpty()) null else DownloadEntry(first, maxOf(open.size - 1, 0), queue.size - open.size)
}

/** The status of a download that waits, in the words that the card and the page of the queue share. */
@Composable
private fun waitingStatus(work: WorkInfo, onWifiOnly: Boolean): String = stringResource(when {
    work.state == WorkInfo.State.BLOCKED -> R.string.download_waiting
    work.state == WorkInfo.State.ENQUEUED && onWifiOnly -> R.string.download_queued_wifi
    else -> R.string.download_queued
})

/**
 * The card of the downloads in the list of what is on the device, and the one entry to the queue from that list. It names the
 * download that transfers or is next in line with its status, then the number of downloads that wait behind it and the number
 * that failed. When only failed downloads are left, it names the queue. A tap opens the queue.
 */
@UnstableApi
@Composable
fun DownloadCard(entry: DownloadEntry, tracks: Map<String, Track>, onWifiOnly: Boolean, onClick: () -> Unit) {
    val first = entry.first
    val transfer = first?.takeIf(::isTransferring)
    val percent = first?.let { downloadPercent(it) } ?: 0
    val named = first?.let { tracks[trackIdOf(it)] }
    val title = if (first == null) stringResource(R.string.downloads_queue_title) else named?.title ?: stringResource(R.string.downloads_unnamed)
    val status = listOfNotNull(
        first?.let { if (transfer != null) stringResource(R.string.download_current_status, percent) else waitingStatus(it, onWifiOnly) },
        entry.waiting.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.downloads_waiting, it, it) },
        entry.failed.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.downloads_failed, it, it) },
    ).joinToString(" · ")
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("download-card")) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(OpenTuneIcons.Download, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    TaggedTitle(title, named?.explicit == true, named?.ai == true, MaterialTheme.typography.titleSmall, maxLines = 1)
                    Text(status, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(OpenTuneIcons.ChevronRight, null)
            }
            // The bar belongs to a download. It shows while the download waits for its turn too, so the card keeps its height when the transfer starts.
            if (first != null) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 14.dp), drawStopIndicator = {})
        }
    }
}

/** The queue of downloads. Each download can be cancelled, and a failed one can be tried again. */
@UnstableApi
@Composable
fun DownloadQueuePage(state: AppState, vm: MainViewModel) {
    val context = LocalContext.current
    val queue = queuedDownloads(state)
    LazyColumn(Modifier.fillMaxSize().testTag("download-queue"), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (queue.isEmpty()) item {
            CenteredInFreeSpace(.6f) {
                Text(stringResource(R.string.downloads_queue_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(queue, key = { it.id }) { work ->
            val track = state.downloadTracks[trackIdOf(work)]
            val transferring = isTransferring(work)
            val percent = downloadPercent(work)
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(OpenTuneIcons.Download, null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        TaggedTitle(track?.title ?: stringResource(R.string.downloads_unnamed), track?.explicit == true, track?.ai == true, MaterialTheme.typography.titleSmall)
                        Text(when {
                            transferring -> stringResource(R.string.download_progress, percent)
                            work.state == WorkInfo.State.FAILED -> context.downloadErrorText(work.outputData.getString("error"))
                            else -> waitingStatus(work, state.settings.downloadOnWifi)
                        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!work.state.isFinished) IconButton(onClick = { vm.cancelDownload(work) }) { Icon(OpenTuneIcons.Close, stringResource(R.string.download_cancel)) }
                    else if (track != null) TextButton(onClick = { vm.download(track) }) { Text(stringResource(R.string.action_retry)) }
                }
                // A download that waits for its next try keeps the bar of how far it came.
                if (transferring || (percent > 0 && !work.state.isFinished)) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp), drawStopIndicator = {})
            }
        }
        // Only a failed download stays in the list, so this is the only case where there is something to clear.
        if (queue.any { it.state == WorkInfo.State.FAILED }) item { TextButton(onClick = vm::clearDownloadHistory, modifier = Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.downloads_clear)) } }
    }
}
