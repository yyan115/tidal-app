package io.github.yyan115.opentune.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * What a page shows in the area that waits for its content: the spinner in the middle of the area,
 * which is all the space that [modifier] leaves. A list shows it through [loadingItem], because an
 * item of a list has no height of its own to fill.
 */
@Composable
fun LoadingArea(
    modifier: Modifier = Modifier,
    color: Color = ProgressIndicatorDefaults.circularColor
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(color = color) }
}

/**
 * The [LoadingArea] of a list that waits for its content. It reaches from the row above it, such as
 * the header of an album or the tabs of the search, to the end of the list, and it is the whole
 * list when there is no row above it. The item measures the area itself, so a page only adds it
 * after its other rows. The area ends above an open keyboard. A list that has no room left keeps
 * the spinner below its last row.
 */
fun LazyListScope.loadingItem() {
    item(key = "loading") {
        val density = LocalDensity.current
        val least = with(density) { 96.dp.roundToPx() }
        val keyboard = WindowInsets.ime.getBottom(density)
        val window = LocalWindowInfo.current.containerSize.height
        var top by remember { mutableIntStateOf(0) }
        var list by remember { mutableIntStateOf(0) }
        var listTop by remember { mutableIntStateOf(0) }
        Box(
            Modifier.fillParentMaxWidth().onGloballyPositioned { item ->
                val around = item.parentLayoutCoordinates ?: return@onGloballyPositioned
                top = item.positionInParent().y.roundToInt()
                list = around.size.height
                listTop = around.positionInWindow().y.roundToInt()
            }
        ) {
            if (list > 0) {
                // A list that is scrolled has the top of the item above its own top. The area is
                // never higher than the list, so the list always has an end.
                val seen = if (keyboard > 0) minOf(list, window - keyboard - listTop) else list
                val height = (seen - top).coerceAtMost(list).coerceAtLeast(least)
                LoadingArea(Modifier.height(with(density) { height.toDp() }))
            }
        }
    }
}
