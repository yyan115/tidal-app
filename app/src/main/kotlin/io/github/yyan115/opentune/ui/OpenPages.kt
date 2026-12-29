package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track

/** A page that opened over the main screens. */
sealed interface OpenPage {
    /** What the page shows. The same page can be open in two places. */
    val key: String
}

/**
 * The page of a release whose songs the app lists itself: a playlist, or an album in offline mode.
 * [error] says why the songs did not load.
 */
data class ReleasePage(
    val release: Release,
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null
) : OpenPage {
    override val key get() = "release:${release.id}"
}

/**
 * A page in its place, with the [number] that it got when it opened. No other page of the app gets
 * the same one, and it stays when a page below is taken away. So a screen finds what it remembers
 * under its number for as long as it is open.
 */
data class OpenedPage(val number: Int, val page: OpenPage)

/**
 * The pages that are open over the main screens, in the order in which they opened. The last one is
 * shown, and Back closes it and shows the one below it, as it was. Every page stands in this one
 * list, so no page can open behind another one. [count] is the number of the next page.
 */
data class OpenPages(val entries: List<OpenedPage> = emptyList(), private val count: Int = 0) {
    val list: List<OpenPage> get() = entries.map { it.page }

    /** The page that is shown, or null while a main screen is shown. */
    val top: OpenPage? get() = entries.lastOrNull()?.page

    /** The release that opened last. A page of TIDAL can lie over it. */
    val release: ReleasePage? get() = list.lastOrNull { it is ReleasePage } as? ReleasePage

    /** Every release that is open, once each. */
    val releases: List<Release>
        get() = list.filterIsInstance<ReleasePage>().map { it.release }.distinctBy { it.id }

    /** The page of the release with [id], or null when none is open. */
    fun of(id: String): ReleasePage? =
        list.firstOrNull { it is ReleasePage && it.release.id == id } as? ReleasePage

    /** Opens a page of TIDAL. */
    fun open(route: PageRoute): OpenPages = add(route)

    /** Opens a release. One that is open already in another place brings its songs along. */
    fun open(release: Release): OpenPages = add(of(release.id) ?: ReleasePage(release))

    /** The page that is shown does not open a second time over itself. */
    private fun add(page: OpenPage): OpenPages =
        if (top?.key == page.key) this else OpenPages(entries + OpenedPage(count, page), count + 1)

    fun back(): OpenPages = copy(entries = entries.dropLast(1))

    /** Closes every page. */
    fun none(): OpenPages = copy(entries = emptyList())

    /**
     * Takes the release with [id] away, wherever it is, and leaves the other pages open. The pages
     * below and above it can be the same one. Then the upper one stays, which may be on the screen,
     * because Back would lead from a page to itself.
     */
    fun without(id: String): OpenPages {
        val left = entries.filterNot { (it.page as? ReleasePage)?.release?.id == id }
        return copy(
            entries = left.filterIndexed { place, it ->
                it.page.key != left.getOrNull(place + 1)?.page?.key
            }
        )
    }

    /**
     * Gives each open page the file of a song that waited for it, taken from [files] by its id. The
     * page stays as it is otherwise.
     */
    fun found(files: Map<String, Track>): OpenPages = copy(
        entries = entries.map { entry ->
            val page = entry.page as? ReleasePage
            if (page == null || page.tracks.none { it.isMissingFile && it.id in files }) {
                entry
            } else {
                val tracks = page.tracks.map { if (it.isMissingFile) files[it.id] ?: it else it }
                entry.copy(page = page.copy(tracks = tracks))
            }
        }
    )

    /**
     * Changes the page of the release with [id], wherever it is. The same release can be open twice
     * with other pages between, and both places show the same songs. Nothing opens when the release
     * is not open any more.
     */
    fun change(id: String, step: (ReleasePage) -> ReleasePage): OpenPages {
        val now = of(id) ?: return this
        val changed = step(now)
        return copy(
            entries = entries.map { if (it.page.key == now.key) it.copy(page = changed) else it }
        )
    }
}
