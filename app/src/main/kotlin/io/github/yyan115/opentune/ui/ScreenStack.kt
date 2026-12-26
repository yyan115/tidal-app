package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.chain

/**
 * The screens of the app as a stack, and the name of each screen. The screen that is shown is the
 * top of the stack. Everything that a screen remembers, such as how far a list is scrolled, the tab
 * that is chosen and the text that was typed, is kept while the screen is on the stack, so it is
 * still there when a screen above it closes. The root of the app keeps it with
 * `SaveableStateProvider`.
 */
object ScreenStack {
    fun settingsPage(page: SettingsPage) = "settings.${page.name}"

    /**
     * A page that opened over the main screens. [depth] is its place on the stack, so the same page
     * twice on the stack has two places.
     */
    fun page(depth: Int, page: OpenPage) = when (page) {
        is PageRoute -> "page:$depth:${page.key}"
        is ReleasePage -> "detail:$depth:${page.release.id}"
    }

    /**
     * The screen that is shown. The order is the order of the choices in the root: the download
     * queue, Settings with its page, the page that opened last, and then the main screen that is
     * chosen with the navigation.
     */
    fun top(
        destination: String,
        settingsOpen: Boolean,
        settingsPage: SettingsPage?,
        downloadsOpen: Boolean,
        opened: OpenPages
    ): String = when {
        downloadsOpen -> DOWNLOADS
        settingsOpen -> settingsPage?.let(::settingsPage) ?: SETTINGS
        else -> opened.top?.let { page(opened.list.lastIndex, it) } ?: destination
    }

    /**
     * Every screen that is on the stack. The main screens, [destinations], stay as long as the app
     * offers them. Most of them need the account of TIDAL, so a sign-out forgets what they
     * remember, such as the open folder and the text in the search field of the library.
     */
    fun onStack(
        destinations: List<String>,
        settingsOpen: Boolean,
        settingsPage: SettingsPage?,
        downloadsOpen: Boolean,
        opened: OpenPages
    ): Set<String> = buildSet {
        addAll(destinations)
        if (settingsOpen) {
            add(SETTINGS)
            chain(settingsPage) { it.parent }.forEach { add(settingsPage(it)) }
        }
        if (downloadsOpen) add(DOWNLOADS)
        opened.list.forEachIndexed { depth, it -> add(page(depth, it)) }
    }

    const val SETTINGS = "settings"
    const val DOWNLOADS = "downloads"
}
