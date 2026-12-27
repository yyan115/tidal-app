package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track

/** A page that opened over the main screens. */
sealed interface OpenPage

/**
 * The page of a release whose songs the app lists itself: a playlist, or an album in offline mode.
 * [error] says why the songs did not load.
 */
data class ReleasePage(
    val release: Release,
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null
) : OpenPage

/**
 * The pages that are open over the main screens, in the order in which they opened. The last one is
 * shown, and Back closes it and shows the one below it, as it was. Every page stands in this one
 * list, so no page can open behind another one.
 */
data class OpenPages(val list: List<OpenPage> = emptyList()) {
    /** The page that is shown, or null while a main screen is shown. */
    val top: OpenPage? get() = list.lastOrNull()

    /** The release that opened last. A page of TIDAL can lie over it. */
    val release: ReleasePage? get() = list.lastOrNull { it is ReleasePage } as? ReleasePage

    /** Every release that is open, once each. */
    val releases: List<Release>
        get() = list.filterIsInstance<ReleasePage>().map { it.release }.distinctBy { it.id }

    /** The page of the release with [id], or null when none is open. */
    fun of(id: String): ReleasePage? =
        list.firstOrNull { it is ReleasePage && it.release.id == id } as? ReleasePage

    /** Opens a page of TIDAL. The page that is shown does not open a second time over itself. */
    fun open(route: PageRoute): OpenPages =
        if ((top as? PageRoute)?.key == route.key) this else OpenPages(list + route)

    /** Opens a release. The one that is shown stays where it is. */
    fun open(release: Release): OpenPages = if ((top as? ReleasePage)?.release?.id == release.id) {
        this
    } else {
        OpenPages(list + (of(release.id) ?: ReleasePage(release)))
    }

    fun back(): OpenPages = OpenPages(list.dropLast(1))

    /** Takes the release with [id] away, wherever it is, and leaves the other pages open. */
    fun without(id: String): OpenPages =
        OpenPages(list.filterNot { it is ReleasePage && it.release.id == id })

    /**
     * Changes the page of the release with [id], wherever it is. The same release can be open twice
     * with other pages between, and both places show the same songs. Nothing opens when the release
     * is not open any more.
     */
    fun change(id: String, step: (ReleasePage) -> ReleasePage): OpenPages {
        val changed = step(of(id) ?: return this)
        return OpenPages(list.map { if (it is ReleasePage && it.release.id == id) changed else it })
    }
}
