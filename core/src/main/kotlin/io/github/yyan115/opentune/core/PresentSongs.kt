package io.github.yyan115.opentune.core

import kotlin.random.Random

/** The songs of a list that have their audio, and the place in them where the listening starts. */
class PresentSongs(val songs: List<Track>, val start: Int) {
    companion object {
        /**
         * [list] without the songs whose file is missing, chosen at [index]. A missing song gives
         * its place to the next one. Null when no song from [index] on has its file.
         */
        fun of(list: List<Track>, index: Int): PresentSongs? {
            val songs = list.filterNot(Track::isMissingFile)
            if (songs.size == list.size) return PresentSongs(list, index)
            val start = list.take(index).count { !it.isMissingFile }
            return if (start < songs.size) PresentSongs(songs, start) else null
        }

        /**
         * A place of [list] for a shuffle to start at. It is a song that has its file and whose
         * id is not in [recent], which holds the songs that played lately, each of those as likely
         * as any other. When all of them played lately, any song that has its file. 0 when no song
         * has its file.
         */
        fun anyStart(
            list: List<Track>,
            random: Random = Random.Default,
            recent: Set<String> = emptySet()
        ): Int {
            val present = list.indices.filterNot { list[it].isMissingFile }
            val choice = RepeatPolicy.dropRecent(present, { list[it].id }, recent)
            return if (choice.isEmpty()) 0 else choice.random(random)
        }
    }
}
