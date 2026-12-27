package io.github.yyan115.opentune.ui

import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * The state of a slider that shows a [value] of its caller. A finger on the slider does not change
 * the state. It calls the slider's callback, and the caller hands the new value in here. A new
 * [range] starts a new state.
 */
@Composable
fun rememberSliderStateOf(value: Float, range: ClosedFloatingPointRange<Float>): SliderState {
    val state = remember(range) { SliderState(value, trackRange = range) }
    state.value = value
    return state
}
