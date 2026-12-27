package io.github.yyan115.opentune.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable

/** The menu that drops down from a button. */
@Composable
fun AppMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    if (expanded) {
        val _ = rememberWindow(onDismissRequest)
    }
    DropdownMenu(expanded, onDismissRequest, content = content)
}
