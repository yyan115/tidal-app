package io.github.yyan115.opentune.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.countString
import io.github.yyan115.opentune.data.BulkDownload
import kotlinx.coroutines.launch

/**
 * The button of a page that downloads all its songs. It is on the page from the first frame and
 * disabled while there is nothing to download. [tracks] lists the songs of the page. The songs that
 * are already on the device are left out, and so are the songs that may not play. A download of
 * more than [BulkDownload.CONFIRM_ABOVE] songs asks first and names how many there are.
 */
@Composable
internal fun DownloadAllButton(
    tracks: suspend (cutShort: (String) -> Unit) -> List<Track>,
    onDownload: (List<Track>) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onTitle: Boolean = false,
    /**
     * Keeps the load and the question of a list whose songs are asked for after the tap, under the
     * name of the list. A list that is there at once has its question here.
     */
    keeper: ListDownloads? = null,
    list: String = "",
    /** The name of the list, which its question carries over whatever is open by then. */
    name: String = ""
) {
    val scope = rememberCoroutineScope()
    val aiAllowed = LocalAiGate.current.allowed
    var pending by remember { mutableStateOf<List<Track>?>(null) }
    val start = {
        if (keeper != null) {
            keeper.start(list, name, aiAllowed, tracks, onDownload)
        } else {
            val _ = scope.launch {
                val missing = BulkDownload.pending(tracks {}, aiAllowed)
                if (BulkDownload.needsConfirmation(missing.size)) {
                    pending = missing
                } else if (missing.isNotEmpty()) {
                    onDownload(missing)
                }
            }
        }
    }
    // On the title of a list the button is a small icon beside the other actions of the title. On a
    // page with a cover it is a button of the row of actions.
    if (onTitle) {
        TitleAction(
            OpenTuneIcons.Download,
            stringResource(R.string.album_download_all),
            start,
            modifier.testTag("download-all"),
            enabled
        )
    } else {
        TuneOutlinedButton(
            onClick = start,
            modifier = modifier.testTag("download-all"),
            enabled = enabled
        ) { Icon(OpenTuneIcons.Download, stringResource(R.string.album_download_all)) }
    }
    pending?.let { songs ->
        DownloadQuestion(songs.size, onDownload = {
            pending = null
            onDownload(songs)
        }, onDismiss = { pending = null })
    }
}

/** The oldest open question about a long list, over whatever the listener looks at. */
@androidx.media3.common.util.UnstableApi
@Composable
internal fun ListDownloadQuestion(state: AppState, vm: MainViewModel) {
    val asked = state.questions.downloads.firstOrNull() ?: return
    DownloadQuestion(asked.songs.size, asked.name, asked.cutShort, onDownload = {
        vm.listDownloads.answered()
        val _ = vm.downloadAll(asked.songs)
    }, onDismiss = vm.listDownloads::answered)
}

/**
 * The question before the download of many songs. [name] names the list when the question can come
 * over another page, and [cutShort] says why the list ends before its end, when it does.
 */
@Composable
private fun DownloadQuestion(
    count: Int,
    name: String = "",
    cutShort: String? = null,
    onDownload: () -> Unit,
    onDismiss: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(countString(R.plurals.download_all_title, count, count)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (name.isNotBlank()) Text(name)
                cutShort?.let { Text(it) }
                Text(stringResource(R.string.download_all_text))
            }
        },
        confirmButton = {
            DialogConfirm(onClick = onDownload) { Text(stringResource(R.string.action_download)) }
        },
        dismissButton = {
            DialogDismiss(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}
