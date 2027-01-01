package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Makes the names that the screens search ready as soon as the lists hold them, off the main
 * thread, so that a key only compares.
 */
internal fun CoroutineScope.keepSearchNamesReady(state: Flow<AppState>): Job =
    launch(Dispatchers.Default) {
        state.map { listOf(it.local, it.favorites, it.albums, it.artists) }
            // A list that stays the same object holds the same entries.
            .distinctUntilChanged { old, new -> old.indices.all { old[it] === new[it] } }
            .collect { lists -> lists.forEach { list -> list.forEach(::prepare) } }
    }

private fun prepare(entry: Any) {
    val _ = when (entry) {
        is Track -> entry.searchText
        is Release -> entry.searchText
        else -> null
    }
}
