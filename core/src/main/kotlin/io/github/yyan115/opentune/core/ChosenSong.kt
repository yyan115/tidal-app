package io.github.yyan115.opentune.core

/**
 * The queue that plays when the listener taps the song [chosen] in this list, and the place in it
 * where it starts.
 *
 * The song is found by its id. Two copies of one song can differ, for example in the time at which
 * each was read or in the file that only the downloaded one has. A song that the list does not hold
 * plays first, and the list follows it.
 */
fun List<Track>.startingAt(chosen: Track): Pair<List<Track>, Int> {
    val place = indexOfFirst { it.id == chosen.id }
    return if (place >= 0) this to place else (listOf(chosen) + this) to 0
}
