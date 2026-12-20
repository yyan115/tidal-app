package io.github.yyan115.opentune.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.R
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The scrollbar of a long list. It shows while the list scrolls and fades [HIDE_AFTER_MS] after the list stops, and only on a list that is at
 * least [MIN_SCREENS] screens long. Its thumb can be dragged, and while it is dragged a bubble beside it names where the list stands, as [label]
 * gives it for the key of the first row that can be read: the first letter of a title or a month. A screen reader finds it as a slider.
 */
@Composable
fun FastScroller(
    state: LazyListState,
    modifier: Modifier = Modifier,
    label: (Any) -> String? = { null }
) {
    val position by remember(state) { derivedStateOf { ListPosition.of(state) } }
    if (!position.long) return
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    // The thumb follows the finger while it is dragged, and the list follows the thumb.
    var dragged by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.isScrollInProgress, dragging) {
        if (state.isScrollInProgress ||
            dragging
        ) {
            shown = true
        } else {
            delay(HIDE_AFTER_MS)
            shown = false
        }
    }
    fun jump(fraction: Float) = scope.launch {
        position.target(fraction).let { (index, offset) -> state.scrollToItem(index, offset) }
    }
    val name = stringResource(R.string.fast_scroll)
    BoxWithConstraints(modifier.fillMaxHeight().width(TOUCH_WIDTH)) {
        val density = LocalDensity.current
        val track = with(density) { (maxHeight - THUMB_HEIGHT).toPx() }.coerceAtLeast(1f)
        val fraction = if (dragging) dragged else position.fraction
        val top = (fraction * track).roundToInt()
        // A screen reader moves the list through this slider. It stands for the whole height and shows nothing.
        Box(
            Modifier.fillMaxHeight().width(
                1.dp
            ).align(Alignment.TopEnd).testTag("fast-scroll").semantics {
                contentDescription = name
                progressBarRangeInfo = ProgressBarRangeInfo(position.fraction, 0f..1f)
                setProgress { target ->
                    jump(target.coerceIn(0f, 1f))
                    true
                }
            }
        )
        AnimatedVisibility(
            shown,
            enter = fadeIn(tween(FADE_IN_MS)),
            exit = fadeOut(tween(FADE_OUT_MS)),
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            Box(
                Modifier.offset {
                    IntOffset(0, top)
                }.size(
                    TOUCH_WIDTH,
                    THUMB_HEIGHT
                ).testTag("fast-scroll-thumb").pointerInput(position.long) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            dragged = position.fraction
                            dragging = true
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                        onVerticalDrag = { change, amount ->
                            change.consume()
                            dragged = (dragged + amount / track).coerceIn(0f, 1f)
                            jump(dragged)
                        }
                    )
                }
            ) {
                Surface(
                    Modifier.align(
                        Alignment.CenterEnd
                    ).padding(end = 4.dp).size(THUMB_WIDTH, THUMB_HEIGHT),
                    shape = RoundedCornerShape(THUMB_WIDTH / 2),
                    color = if (dragging) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(
                            alpha = 0.6f
                        )
                    }
                ) {
                }
            }
        }
        val text = if (dragging) position.firstKey?.let(label) else null
        if (text != null) {
            val bubble = with(density) { BUBBLE_SIZE.toPx() }
            // The bubble is wider than the strip of the scrollbar, so it takes the width of its text and stands beside the strip.
            Surface(
                Modifier.align(
                    Alignment.TopEnd
                ).wrapContentWidth(Alignment.End, unbounded = true).offset {
                    IntOffset(
                        -with(density) {
                            (
                                TOUCH_WIDTH +
                                    4.dp
                                ).roundToPx()
                        },
                        (
                            top + with(density) { THUMB_HEIGHT.toPx() } / 2 -
                                bubble / 2
                            ).roundToInt()
                    )
                }
                    .widthIn(min = BUBBLE_SIZE).testTag("fast-scroll-label"),
                shape = RoundedCornerShape(BUBBLE_SIZE / 2),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Box(
                    Modifier.size(
                        width = androidx.compose.ui.unit.Dp.Unspecified,
                        height = BUBBLE_SIZE
                    ).padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text,
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** Where a list stands, from the rows that show. The rows that do not show are taken to be as high as those that do. */
data class ListPosition(
    val long: Boolean,
    val fraction: Float,
    val firstKey: Any?,
    private val total: Int,
    private val shownRows: Float,
    private val rowHeight: Float
) {
    /** The row and the offset in it that put the list at [fraction] of its length. */
    fun target(fraction: Float): Pair<Int, Int> {
        // The place is an estimate, because the rows differ in height. At the bottom the list stands at its end: a screen past the top of the last row.
        if (fraction >= 1f && total > 0) return total - 1 to (shownRows * rowHeight).roundToInt()
        val row = fraction * (total - shownRows).coerceAtLeast(0f)
        val index = row.toInt().coerceIn(0, (total - 1).coerceAtLeast(0))
        return index to ((row - index) * rowHeight).roundToInt()
    }

    companion object {
        private val none = ListPosition(false, 0f, null, 0, 0f, 0f)

        fun of(state: LazyListState): ListPosition = of(
            state.layoutInfo.totalItemsCount,
            state.layoutInfo.viewportSize.height,
            state.layoutInfo.visibleItemsInfo.map {
                it.size
            },
            state.firstVisibleItemIndex,
            state.firstVisibleItemScrollOffset,
            // A row that is more than half above the list cannot be read, so the bubble names the one below it.
            state.layoutInfo.run {
                (
                    visibleItemsInfo.firstOrNull {
                        it.offset + it.size / 2 >=
                            viewportStartOffset
                    }
                        ?: visibleItemsInfo.lastOrNull()
                    )?.key
            }
        )

        /** [sizes] are the heights of the rows that show, [first] the row at the top and [offset] how far it is scrolled out of view. */
        fun of(
            total: Int,
            viewport: Int,
            sizes: List<Int>,
            first: Int,
            offset: Int,
            firstKey: Any?
        ): ListPosition {
            if (total == 0 || viewport <= 0 || sizes.isEmpty()) return none
            val rowHeight = sizes.average().toFloat().coerceAtLeast(1f)
            val long = total * rowHeight >= MIN_SCREENS * viewport
            val shownRows = viewport / rowHeight
            val scrollable = (total - shownRows).coerceAtLeast(1f)
            val row = first + offset / (sizes.first().coerceAtLeast(1)).toFloat()
            return ListPosition(
                long,
                (row / scrollable).coerceIn(0f, 1f),
                firstKey,
                total,
                shownRows,
                rowHeight
            )
        }

        /** The letter under which [text] stands in a list sorted by it. A title that starts with a digit or a sign stands under #. */
        fun letter(text: String): String? {
            val first = text.trim().firstOrNull() ?: return null
            return if (first.isLetter()) first.uppercase(Locale.getDefault()) else "#"
        }

        /** The month and year of [millis], as a list sorted by the time a song was added names its parts. */
        fun month(millis: Long): String? = if (millis <= 0) {
            null
        } else {
            java.text.SimpleDateFormat(
                android.text.format.DateFormat.getBestDateTimePattern(
                    Locale.getDefault(),
                    "MMMyyyy"
                ),
                Locale.getDefault()
            ).format(java.util.Date(millis))
        }
    }
}

/** A list that is shorter than this many screens is scrolled through by hand, so it shows no scrollbar. */
const val MIN_SCREENS = 4
private const val HIDE_AFTER_MS = 1_500L
private const val FADE_IN_MS = 150
private const val FADE_OUT_MS = 300
private val THUMB_WIDTH = 6.dp
private val THUMB_HEIGHT = 48.dp
private val TOUCH_WIDTH = 32.dp
private val BUBBLE_SIZE = 56.dp
