package io.github.yyan115.opentune.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * What a finger does with an element. Android takes a gesture over when it is one of its own, such
 * as the back gesture from an edge of the screen, and the element then gets a cancel in place of a
 * lift. By then the element can have followed the finger far enough to act, which it must not do.
 */
internal enum class Finger { Down, Lifted, TakenOver }

/** Reports what a finger does with the element, before the children of the element handle it. */
internal fun Modifier.onFinger(changed: (Finger) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val changes = awaitPointerEvent(PointerEventPass.Initial).changes
            if (changes.any { it.pressed }) {
                changed(Finger.Down)
            } else if (changes.any { it.previousPressed }) {
                // A cancel arrives as a lift that is consumed before any element has seen it.
                changed(if (changes.any { it.isConsumed }) Finger.TakenOver else Finger.Lifted)
            }
        }
    }
}
