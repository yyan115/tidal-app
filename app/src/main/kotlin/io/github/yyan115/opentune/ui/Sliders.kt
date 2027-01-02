package io.github.yyan115.opentune.ui

import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/** The state that the slider has used last. */
private class LastSlider(var state: SliderState? = null)

/**
 * The state of a slider that shows a [value] of its caller. A finger on the slider does not change
 * the state. It calls the slider's callback, and the caller hands the new value in here. A new
 * [range] starts a new state, which waits while a finger drags: a new one counts the finger from
 * the left end.
 */
@Composable
fun rememberSliderStateOf(value: Float, range: ClosedFloatingPointRange<Float>): SliderState {
    val last = remember { LastSlider() }
    val used = last.state?.takeIf { it.isDragging }?.trackRange ?: range
    val state = remember(used) { SliderState(value, trackRange = used) }
    last.state = state
    state.value = value
    return state
}
