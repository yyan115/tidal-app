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

/**
 * The songs of this list, each as [held] has it where that one is equal. A reading of the library
 * makes every song anew, and the names that a song has ready would be made again for each one at
 * every reading, which a queue of downloads or a scan asks for again and again.
 */
internal fun List<Track>.keeping(held: List<Track>): List<Track> {
    // Most songs stand at the place where they stood, and only the others are looked up.
    val byId by lazy { held.associateBy(Track::id) }
    return mapIndexed { place, song ->
        val before = held.getOrNull(place)?.takeIf { it.id == song.id } ?: byId[song.id]
        before?.takeIf { it == song } ?: song
    }
}

private fun prepare(entry: Any) {
    val _ = when (entry) {
        is Track -> entry.searchText
        is Release -> entry.searchText
        else -> null
    }
}
