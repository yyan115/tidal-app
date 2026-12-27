package io.github.yyan115.opentune.ui

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * The windows that lie over the pages: every dialog, sheet and menu of the app. Each one says here
 * while it is open, wherever its state is, so also one that a screen draws itself. So a tap outside
 * the screens can close them all, and knows what the listener is working on.
 */
class Windows : ViewModel() {
    /** What a window is. A question asks the listener something. */
    enum class Kind { Question, Sheet }

    /** An open window. [close] does what a tap beside it does. */
    class Window(val number: Int, val kind: Kind, val close: () -> Unit) {
        /** Whether the listener has typed in it. */
        var typed by mutableStateOf(false)
    }

    private val open = mutableStateListOf<Window>()
    private var made = 0

    fun window(kind: Kind, close: () -> Unit) = Window(made++, kind, close)

    fun show(window: Window) {
        open.add(window)
    }

    fun leave(window: Window) {
        open.remove(window)
    }

    /** A mark for this moment. A window that opens from now on has this number or a higher one. */
    fun mark(): Int = made

    /**
     * Whether the listener is working on something: they typed in a window, or it asks them
     * something that they opened since the [mark] of a tap on a link.
     */
    fun inUse(mark: Int): Boolean =
        open.any { it.typed || (it.kind == Kind.Question && it.number >= mark) }

    /** Whether a window lies over the screen. */
    fun covering(): Boolean = open.isNotEmpty()

    fun closeAll() = open.toList().forEach { it.close() }
}

/** The window around this part of the screen, or null on a screen. */
private val LocalWindow = compositionLocalOf<Windows.Window?> { null }

/** Says that a window is open for as long as it is composed. [onClose] closes it. */
@Composable
fun rememberWindow(onClose: () -> Unit, kind: Windows.Kind = Windows.Kind.Sheet): Windows.Window {
    val windows: Windows = viewModel()
    val close by rememberUpdatedState(onClose)
    val window = remember(windows) { windows.window(kind) { close() } }
    DisposableEffect(window) {
        windows.show(window)
        onDispose { windows.leave(window) }
    }
    return window
}

/** The content of [window], whose text fields tell it that the listener typed. */
@Composable
fun InWindow(window: Windows.Window?, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalWindow provides window, content = content)
}

/** What a field that holds its own text takes, so that its window knows that it was typed in. */
@Composable
fun typingInput(): InputTransformation {
    val window = LocalWindow.current
    return remember(window) { InputTransformation { window?.typed = true } }
}

/** What a text field calls with each change of the listener: [onTyped], and its window knows. */
@Composable
fun typing(onTyped: (String) -> Unit): (String) -> Unit {
    val window = LocalWindow.current
    return {
        window?.typed = true
        onTyped(it)
    }
}
