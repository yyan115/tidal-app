package io.github.yyan115.opentune.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.countString

/** A playlist folder in the library. */
@Composable
fun FolderRow(folder: Release, onOpen: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(
            onClick = onOpen
        ).padding(start = 24.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            Modifier.size(60.dp),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    OpenTuneIcons.Folder,
                    null,
                    Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(
                folder.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            Text(
                countString(
                    R.plurals.folder_summary,
                    folder.subtitle.toIntOrNull() ?: 0,
                    folder.subtitle.toIntOrNull() ?: 0
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(
                    OpenTuneIcons.MoreVert,
                    stringResource(R.string.folder_options, folder.title),
                    Modifier.size(20.dp)
                )
            }
            AppMenu(menu, { menu = false }) {
                DropdownMenuItem(text = {
                    Text(stringResource(R.string.action_rename))
                }, onClick = {
                    menu = false
                    onRename()
                })
                DropdownMenuItem(text = {
                    Text(stringResource(R.string.folder_delete))
                }, onClick = {
                    menu = false
                    onDelete()
                })
            }
        }
    }
}

/**
 * A TIDAL playlist in the library, with an option to move it into a folder when it belongs to the
 * listener.
 */
@Composable
fun PlaylistRow(playlist: Release, canMove: Boolean, onMove: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(
            onClick = onOpen
        ).padding(start = 24.dp, end = if (canMove) 8.dp else 24.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(playlist.artwork, null, Modifier.size(60.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(
                playlist.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            Text(
                playlist.artist.ifBlank { playlist.subtitle },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (canMove) {
            IconButton(onClick = onMove) {
                Icon(
                    OpenTuneIcons.Folder,
                    stringResource(R.string.playlist_move_description, playlist.title),
                    Modifier.size(20.dp)
                )
            }
        } else {
            Icon(
                OpenTuneIcons.ChevronRight,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun NameDialog(
    title: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onClose: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AppDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name,
                typing {
                    name = it
                },
                label = { Text(stringResource(R.string.field_name)) },
                singleLine = true
            )
        },
        confirmButton = {
            DialogConfirm(enabled = name.isNotBlank(), onClick = {
                onConfirm(name.trim())
                onClose()
            }) { Text(confirm) }
        },
        dismissButton = {
            DialogDismiss(onClick = onClose) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

/**
 * Asks for the folder that [playlist] moves to. [status] says what the app knows of the [folders],
 * and [onRetry] asks for them again.
 */
@Composable
fun MoveToFolderDialog(
    playlist: Release,
    folders: List<Release>,
    status: ListStatus,
    onRetry: () -> Unit,
    onPick: (String) -> Unit,
    onClose: () -> Unit
) {
    AppDialog(onDismissRequest = onClose, title = {
        Text(stringResource(R.string.move_title, playlist.title))
    }, text = {
        Column {
            // The names start on the line of the title above them.
            TextButton(onClick = {
                onPick(TidalClient.ROOT_FOLDER)
                onClose()
            }, contentPadding = FromTheStart, modifier = Modifier.widthIn(min = 1.dp)) {
                Text(stringResource(R.string.folder_top_level))
            }
            folders.filter { it.type == ReleaseType.FOLDER }.forEach { folder ->
                TextButton(onClick = {
                    onPick(folder.id)
                    onClose()
                }, contentPadding = FromTheStart, modifier = Modifier.widthIn(min = 1.dp)) {
                    Text(folder.title)
                }
            }
            if (status == ListStatus.Loading) {
                Box(Modifier.fillMaxWidth().height(96.dp)) { LoadingArea() }
            } else if (folders.none { it.type == ReleaseType.FOLDER }) {
                Text(
                    when (status) {
                        is ListStatus.Failed ->
                            status.message ?: stringResource(R.string.page_error_generic)

                        ListStatus.Offline -> stringResource(R.string.page_error_offline)

                        else -> stringResource(R.string.folder_none_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (status is ListStatus.Failed) {
                    TextButton(
                        onRetry,
                        Modifier.widthIn(min = 1.dp),
                        contentPadding = FromTheStart
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }
        }
    }, confirmButton = {
        DialogDismiss(onClick = onClose) { Text(stringResource(R.string.action_cancel)) }
    })
}
