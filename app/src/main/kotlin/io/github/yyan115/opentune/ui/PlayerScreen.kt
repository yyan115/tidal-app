package io.github.yyan115.opentune.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.formatDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * A row of the queue. The id is the identity of the row while it is dragged, because a track can
 * stand in the queue more than once.
 */
private class QueueEntry(val uid: Long, val track: Track)

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun QueueSheet(state: AppState, vm: MainViewModel, onClose: () -> Unit) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var save by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val queue = state.playback.queue
    val current = state.playback.index
    val entries = remember { mutableStateListOf<QueueEntry>() }
    var nextUid by remember { mutableLongStateOf(0L) }
    var dragged by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // The place of each row before the drag that runs, which two copies of one song go by.
    var beforeDrag by remember { mutableStateOf(emptyMap<Long, Long>()) }
    val listState = rememberLazyListState()
    // The row that is dragged holds the functions of the drawing in which it was made.
    val latest by rememberUpdatedState(queue)
    // The sheet shows its own copy while a row is dragged. The player gets one move when the row is
    // dropped.
    LaunchedEffect(queue, dragged) {
        if (dragged == null && entries.map { it.track.id } != queue.map { it.id }) {
            entries.clear()
            // One change of the list for the whole queue, so that a long one does not hold up the
            // screen.
            entries.addAll(queue.mapIndexed { place, track -> QueueEntry(nextUid + place, track) })
            nextUid += queue.size
        }
    }
    LaunchedEffect(Unit) { if (current > 0) listState.scrollToItem((current - 1).coerceAtLeast(0)) }
    // Moves the held song to the row over which its middle stands.
    fun settle() {
        val uid = dragged ?: return
        val items = listState.layoutInfo.visibleItemsInfo
        val item = items.firstOrNull { it.key == uid } ?: return
        // A move changes the layout one frame later. Until the rows stand where the list says,
        // their positions would give a wrong target.
        val shown = items.map { it.key }.filterIsInstance<Long>()
        if (shown != entries.map { it.uid }.filter { it in shown }) return
        val centre = item.offset + dragOffset + item.size / 2f
        val target = items.firstOrNull {
            it.key != uid && it.key is Long && centre >= it.offset && centre <= it.offset + it.size
        }
            ?: return
        val from = entries.indexOfFirst { it.uid == uid }
        val to = entries.indexOfFirst { it.uid == target.key }
        if (from < 0 || to < 0) return
        // The list holds on to its first visible row, and would go along when that row moves.
        val first = listState.firstVisibleItemIndex
        if (from == first || to == first) {
            listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        }
        entries.add(to, entries.removeAt(from))
        dragOffset += item.offset - target.offset
    }
    fun drag(delta: Float) {
        dragOffset += delta
        settle()
    }
    // A song that is held at the top or the bottom moves the list for as long as it stays there,
    // also while the finger rests.
    LaunchedEffect(dragged) {
        val uid = dragged ?: return@LaunchedEffect
        // Frames are asked for only while the row pulls the list and the list can still move.
        snapshotFlow { listState.pullAtEdge(uid, dragOffset) != 0f }.collectLatest { pulls ->
            var before = withFrameNanos { it }
            while (pulls) {
                val now = withFrameNanos { it }
                val seconds = (now - before) / NANOS_PER_SECOND
                before = now
                // The row stays under the finger while the list moves below it.
                dragOffset += listState.scrollBy(listState.pullAtEdge(uid, dragOffset) * seconds)
                settle()
            }
        }
    }

    // A row moves when a row above it leaves, so the place of a row is looked up at the moment it
    // is removed.
    fun removeRow(uid: Long) {
        val at = entries.indexOfFirst { it.uid == uid }
        if (at >= 0) {
            entries.removeAt(at)
            vm.removeQueue(at)
        }
    }
    fun drop() {
        val uid = dragged ?: return
        val order = entries.map { beforeDrag.getValue(it.uid) to it.track.id }
        val held = beforeDrag.getValue(uid)
        queueMove(order, held, latest.map(Track::id))?.let { (from, to) -> vm.moveQueue(from, to) }
        dragged = null
        dragOffset = 0f
    }
    // The sheet opens full, and a drag down closes it. A sheet that opens at part of the screen
    // read a drag as a move to a position it did not have.
    AppSheet(onDismissRequest = onClose) {
        // The sheet always has its full height, so that it does not grow and shrink with the queue,
        // and an empty queue has the same sheet as a long one. The title and the tools stay where
        // they are, and only the songs scroll.
        Column(
            Modifier.fillMaxWidth().fillMaxHeight().navigationBarsPadding().testTag("queue-sheet")
        ) {
            SectionTitle(
                stringResource(R.string.queue_title),
                if (queue.isNotEmpty()) stringResource(R.string.action_clear) else null,
                onAction = { confirmClear = true }
            )
            if (queue.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = {
                        name = state.playback.source
                        save = true
                    }) {
                        Icon(OpenTuneIcons.PlaylistAdd, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.queue_save))
                    }
                    Spacer(Modifier.weight(1f))
                    if (state.playback.shuffle) {
                        Row(
                            Modifier.padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // A status is drawn in the colour of secondary text, because the colour
                            // of an action tells the listener that it can be pressed.
                            Icon(
                                OpenTuneIcons.Shuffle,
                                null,
                                Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                stringResource(R.string.queue_shuffled),
                                Modifier.padding(start = 6.dp).testTag("queue-shuffled"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f).testTag("queue-list"),
                state = listState,
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                if (queue.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            OpenTuneIcons.PlaylistPlay,
                            stringResource(R.string.queue_empty_title),
                            stringResource(R.string.queue_empty_text)
                        )
                    }
                }
                // One block for the whole queue. A block for each song would be made again,
                // thousands of them, at every change of the sheet.
                itemsIndexed(entries.toList(), key = { _, entry -> entry.uid }) { index, entry ->
                    val track = entry.track
                    val playing = (index == current && dragged == null) ||
                        (dragged != null && entry.track === queue.getOrNull(current))
                    val lifted = dragged == entry.uid
                    val moveUp = stringResource(R.string.queue_move_up, track.title)
                    val moveDown = stringResource(R.string.queue_move_down, track.title)
                    val remove = stringResource(R.string.queue_remove, track.title)
                    val dismiss = rememberSwipeToDismissBoxState()
                    var finger by remember { mutableStateOf(Finger.Lifted) }
                    LeaveWhenLetGo(dismiss, { finger }, { dragged == null }) {
                        removeRow(entry.uid)
                    }
                    SwipeToDismissBox(
                        dismiss,
                        // The held row follows the finger, so it is not moved a second time.
                        modifier = (if (lifted) Modifier else Modifier.animateItem()).zIndex(
                            if (lifted) 1f else 0f
                        ).graphicsLayer {
                            if (lifted) {
                                translationY = dragOffset
                            }
                        }.onFinger { finger = it },
                        // The cross sits on the side that the row uncovers, whichever way the
                        // row moves.
                        backgroundContent = {
                            Box(
                                Modifier.fillMaxSize().background(
                                    MaterialTheme.colorScheme.errorContainer
                                ).padding(horizontal = 24.dp),
                                contentAlignment = if (dismiss.dismissDirection ==
                                    SwipeToDismissBoxValue.StartToEnd
                                ) {
                                    Alignment.CenterStart
                                } else {
                                    Alignment.CenterEnd
                                }
                            ) {
                                Icon(
                                    OpenTuneIcons.Close,
                                    null,
                                    Modifier.testTag("queue-remove-icon"),
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    ) {
                        Surface(
                            color = if (lifted) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            shadowElevation = if (lifted) 6.dp else 0.dp
                        ) {
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    vm.jumpTo(index)
                                }.padding(start = 24.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
                                    .semantics {
                                        customActions = listOf(
                                            CustomAccessibilityAction(moveUp) {
                                                if (index > 0) {
                                                    entries.add(
                                                        index - 1,
                                                        entries.removeAt(index)
                                                    )
                                                    vm.moveQueue(index, index - 1)
                                                    true
                                                } else {
                                                    false
                                                }
                                            },
                                            CustomAccessibilityAction(moveDown) {
                                                if (index < entries.lastIndex) {
                                                    entries.add(
                                                        index + 1,
                                                        entries.removeAt(index)
                                                    )
                                                    vm.moveQueue(index, index + 1)
                                                    true
                                                } else {
                                                    false
                                                }
                                            },
                                            CustomAccessibilityAction(remove) {
                                                removeRow(entry.uid)
                                                true
                                            }
                                        )
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    TrackArtwork(
                                        track,
                                        null,
                                        Modifier.size(44.dp).graphicsLayer {
                                            alpha = if (index < current) .5f else 1f
                                        }
                                    )
                                    if (playing) {
                                        Box(
                                            Modifier.size(44.dp).background(
                                                MaterialTheme.colorScheme.scrim.copy(
                                                    alpha = .55f
                                                ),
                                                MaterialTheme.shapes.small
                                            ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                OpenTuneIcons.GraphicEq,
                                                stringResource(R.string.queue_now_playing),
                                                Modifier.size(22.dp),
                                                tint = Color.White
                                            )
                                        }
                                    }
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                    TaggedTitle(
                                        track.title,
                                        track.explicit,
                                        track.ai,
                                        MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        fontWeight = if (playing) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Normal
                                        },
                                        // A played song is dimmed as a whole: its title takes
                                        // the colour of the line below it.
                                        color = when {
                                            playing -> MaterialTheme.colorScheme.primary

                                            index < current ->
                                                MaterialTheme.colorScheme.onSurfaceVariant

                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                    Row(
                                        Modifier.padding(top = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (track.isFile) {
                                            LocalBadge(Modifier.padding(end = 6.dp))
                                        }
                                        Text(
                                            track.artist,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Icon(
                                    OpenTuneIcons.DragHandle,
                                    stringResource(R.string.queue_reorder, track.title),
                                    Modifier.size(
                                        44.dp
                                    ).padding(10.dp).pointerInput(entry.uid) {
                                        detectDragGestures(
                                            onDragStart = {
                                                dragged = entry.uid
                                                dragOffset = 0f
                                                beforeDrag = entries.withIndex().associate {
                                                    it.value.uid to it.index.toLong()
                                                }
                                            },
                                            onDragEnd = { drop() },
                                            onDragCancel = { drop() },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                drag(amount.y)
                                            }
                                        )
                                    },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (save) {
        NewPlaylistDialog(
            accountAvailable =
                state.signedIn && !state.settings.offline && queue.none(Track::isFile),
            initialName = name,
            onCreate = { title, home ->
                vm.saveQueueAsPlaylist(title, home)
                save = false
            },
            onClose = { save = false }
        )
    }
    if (confirmClear) {
        AppDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.queue_clear_title)) },
            text = { Text(stringResource(R.string.queue_clear_text)) },
            confirmButton = {
                DialogConfirm(destructive = true, onClick = {
                    vm.clearQueue()
                    confirmClear = false
                }) { Text(stringResource(R.string.action_clear)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    confirmClear = false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

/**
 * Calls [leave] when a row is let go on its way out, so that the song is gone at once and does not
 * wait for the end of the swipe. The row comes back when Android took the gesture over, and when
 * [allowed] is false, which it is while a row is dragged to another place.
 */
@Composable
private fun LeaveWhenLetGo(
    state: SwipeToDismissBoxState,
    finger: () -> Finger,
    allowed: () -> Boolean,
    leave: () -> Unit
) {
    LaunchedEffect(state) {
        while (true) {
            snapshotFlow {
                state.targetValue != SwipeToDismissBoxValue.Settled && finger() != Finger.Down
            }.first { it }
            if (finger() == Finger.Lifted && allowed()) {
                leave()
                break
            }
            try {
                state.reset()
            } catch (cancelled: CancellationException) {
                //noinspection SilentCatch: a touch stops the row on its way back, and it is looked at again when it is let go
                currentCoroutineContext().ensureActive()
            }
        }
    }
}

private const val ROWS_PER_SECOND = 10
private const val NANOS_PER_SECOND = 1_000_000_000f

/**
 * The move that puts the song with [held] behind the song that it was dropped behind, as places in
 * [now], or null when there is nothing to move. A car or a watch can change the queue under the
 * finger, so the songs of the rows in [shown] are looked up in the queue as it is now. Each row has
 * the number of its place before the drag and the id of its song.
 */
internal fun queueMove(
    shown: List<Pair<Long, String>>,
    held: Long,
    now: List<String>
): Pair<Int, Int>? {
    // Two places of one song are told apart by which of them comes first.
    fun place(row: Pair<Long, String>): Int {
        val earlier = shown.count { it.second == row.second && it.first < row.first }
        return now.indices.filter { now[it] == row.second }.getOrElse(earlier) { -1 }
    }
    val dropped = shown.indexOfFirst { it.first == held }
    val from = if (dropped < 0) -1 else place(shown[dropped])
    if (from < 0) return null
    val above = shown.subList(0, dropped).asReversed().firstNotNullOfOrNull { row ->
        place(row).takeIf { it >= 0 }
    } ?: -1
    val to = if (above < from) above + 1 else above
    return (from to to).takeIf { to != from }
}

/**
 * How fast the list moves under the row with [uid] that is held [offset] pixels from its place, in
 * pixels each second: downward when positive, and faster the nearer the row is to an edge.
 */
private fun LazyListState.pullAtEdge(uid: Long, offset: Float): Float {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.key == uid } ?: return 0f
    val height = item.size.toFloat().coerceAtLeast(1f)
    val middle = item.offset + offset + height / 2
    val above = (layoutInfo.viewportStartOffset + height - middle) / height
    val below = (middle - (layoutInfo.viewportEndOffset - height)) / height
    val down = if (canScrollForward) below.coerceIn(0f, 1f) else 0f
    val up = if (canScrollBackward) above.coerceIn(0f, 1f) else 0f
    return height * ROWS_PER_SECOND * (down - up)
}
