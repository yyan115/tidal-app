package io.github.yyan115.opentune.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * The windows that lie over the pages: every dialog, sheet and menu of the app. Each one says here
 * while it is open, wherever its state is, so also one that a screen draws itself. So a tap outside
 * the screens can close them all.
 */
class Windows : ViewModel() {
    /** An open window. [close] does what a tap beside it does. */
    class Window(val close: () -> Unit)

    private val open = mutableStateListOf<Window>()

    fun show(window: Window) {
        open.add(window)
    }

    fun leave(window: Window) {
        open.remove(window)
    }

    /** Whether a window lies over the screen. */
    fun covering(): Boolean = open.isNotEmpty()

    fun closeAll() = open.toList().forEach { it.close() }
}

/** Says that a window is open for as long as it is composed. [onClose] closes it. */
@Composable
fun rememberWindow(onClose: () -> Unit) {
    val windows: Windows = viewModel()
    val close by rememberUpdatedState(onClose)
    DisposableEffect(windows) {
        val window = Windows.Window { close() }
        windows.show(window)
        onDispose { windows.leave(window) }
    }
}
