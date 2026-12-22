package io.github.yyan115.opentune.core

import kotlin.math.abs

/**
 * The tries to play a song again after the phone failed to play it, each with its wait in
 * milliseconds. The first try comes at once. The later ones leave Android the time to start a
 * service again that has ended.
 *
 * The tries belong to one song and to the place where it failed. Another song has all of them, and
 * so has a song that fails at another place, because it played in between.
 */
class SongTries(private val waits: List<Long> = DEFAULT_WAITS) {
    private var song: String? = null
    private var placeMs = 0L
    private var used = 0

    /**
     * The wait before the next try of [song], which failed at [positionMs], or null when it has
     * had [most] tries there.
     */
    fun next(song: String, positionMs: Long, most: Int = waits.size): Long? {
        if (song != this.song || abs(positionMs - placeMs) >= OTHER_PLACE_MS) used = 0
        this.song = song
        placeMs = positionMs
        if (used >= most) return null
        return waits.getOrNull(used)?.also { used++ }
    }

    /** The player moved to another song, or the listener chose one. */
    fun reset() {
        song = null
    }

    companion object {
        val DEFAULT_WAITS = listOf(0L, 1_000L, 3_000L)

        /** Two failures of a song that lie this far apart are two failures and not one. */
        const val OTHER_PLACE_MS = 5_000L
    }
}
