package io.github.yyan115.opentune.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

/**
 * Keeps what each screen remembers while the screen is on the stack of [ScreenStack], and forgets
 * it when the screen leaves the stack. Android can build the activity again in between, as for
 * another theme or text size, and it brings back what the screens remember. So the [names] of the
 * screens come back with it.
 */
class KeptScreens internal constructor(
    private val holder: SaveableStateHolder,
    private val names: MutableSet<String>
) {
    /** Shows the screen [name] with what it remembers. */
    @Composable
    fun Show(name: String, screen: @Composable () -> Unit) = holder.SaveableStateProvider(name) {
        SideEffect { names += name }
        screen()
    }

    internal fun keepOnly(onStack: Set<String>) {
        names.filter { it !in onStack }.forEach {
            holder.removeState(it)
            names -= it
        }
    }
}

/** The screens that are [onStack], see [KeptScreens]. */
@Composable
fun rememberKeptScreens(onStack: Set<String>): KeptScreens {
    val holder = rememberSaveableStateHolder()
    val names = rememberSaveable(
        saver = listSaver<MutableSet<String>, String>({ it.toList() }, { it.toMutableSet() })
    ) { mutableSetOf() }
    val screens = remember(holder, names) { KeptScreens(holder, names) }
    LaunchedEffect(screens, onStack) { screens.keepOnly(onStack) }
    return screens
}
