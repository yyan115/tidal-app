package io.github.yyan115.opentune.ui

import androidx.annotation.StringRes
import io.github.yyan115.opentune.R

enum class LibrarySort(@StringRes val label: Int) {
    Recent(R.string.sort_recent),
    Title(R.string.sort_title),
    Artist(R.string.sort_artist)
}

/**
 * Puts a list of the library in the order that the listener chose. The screen draws again at every
 * step of a download, and a list of thousands of songs must not be sorted again for that. The
 * sorted list is kept until [of] gets another list or another order. A list counts as another one
 * when it is another object, which is what a change of the library gives, and its content is not
 * compared.
 */
class LibraryOrder<T>(private val title: (T) -> String, private val artist: (T) -> String) {
    private var source: List<T>? = null
    private var order: LibrarySort? = null
    private var sorted: List<T> = emptyList()

    fun of(list: List<T>, sort: LibrarySort): List<T> {
        if (list !== source || sort != order) {
            sorted = when (sort) {
                LibrarySort.Recent -> list

                LibrarySort.Title -> list.sortedBy { title(it).lowercase() }

                LibrarySort.Artist -> list.sortedWith(
                    compareBy({ artist(it).lowercase() }, { title(it).lowercase() })
                )
            }
            source = list
            order = sort
        }
        return sorted
    }
}
