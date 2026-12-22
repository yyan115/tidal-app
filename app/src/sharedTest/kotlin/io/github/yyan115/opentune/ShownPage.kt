package io.github.yyan115.opentune

/**
 * The name of the page that the app shows, from what a test can read of its windows. The run of the
 * Monkey with the fake TIDAL reads it every second, so that its report says which pages the touches
 * reached. A sheet or a dialog that lies over a page gives the name, because it takes the touches.
 */
object ShownPage {
    /**
     * One window of the app: the activity ([main]), the full player, a sheet, a dialog or a menu.
     * [tags] are the test tags in it, and [texts] are its texts, which only a sheet needs.
     */
    class Window(val main: Boolean, val tags: Set<String>, val texts: Set<String> = emptySet())

    /**
     * What the app shows. [title] is the text of the title line, which a page of TIDAL and a list
     * of songs do not have. [route] is the path of the page of TIDAL on top and [detail] the kind
     * of the list of songs. [playerOpen] says that the full player fills the screen, because its
     * window is there while it slides as well.
     */
    class Seen(
        val windows: List<Window>,
        val title: String? = null,
        val route: String? = null,
        val detail: String? = null,
        val playerOpen: Boolean = false
    )

    /**
     * The words of the app that name a page, in the language of the phone: the titles of the pages
     * by their text, and a text that only one sheet has with the name of that sheet.
     */
    class Words(val titles: Map<String, String>, val sheets: List<Pair<String, String>>)

    const val PLAYER = "Full player"
    const val OUTSIDE = "Not in front"

    /** A page without a name, such as one that is on its way in or out. */
    const val UNKNOWN = "Other page"
    private const val PLAYER_TAG = "player-container"

    /** The sheets and dialogs with a tag, the one on top first. */
    private val over = listOf(
        "app-dialog" to "Dialog",
        "credits-sheet" to "Credits",
        "add-songs-search" to "Add songs",
        "queue-sheet" to "Queue"
    )

    /** What fills the screen above the pages, the one on top first. */
    private val full = listOf(
        "video-player" to "Video",
        "lyrics-panel" to "Lyrics",
        PLAYER_TAG to PLAYER,
        "signing-in" to "Signing in",
        "welcome" to "Welcome",
        "setup" to "Permissions at the start"
    )
    private val inPlayer = setOf("lyrics-panel", PLAYER_TAG)

    /** Every test tag that this object looks for, so that a rule can look for them in the app. */
    val tags = (over + full).map { it.first } + "page-title"

    private val routes = listOf(
        "pages/artist" to "Artist",
        "pages/album" to "Album",
        "pages/mix" to "Mix",
        "pages/explore" to "Explore",
        "pages/my_collection_my_mixes" to "My mixes",
        "pages/single-module-page" to "View all"
    )

    fun name(seen: Seen, words: Words): String {
        val tags = seen.windows.flatMapTo(HashSet()) { it.tags }
        over.firstOrNull { it.first in tags }?.let { return it.second }
        val sheet = seen.windows.lastOrNull {
            !it.main && PLAYER_TAG !in it.tags && it.texts.isNotEmpty()
        }
        if (sheet != null) {
            return words.sheets.firstOrNull { it.first in sheet.texts }?.second ?: "Other sheet"
        }
        full.firstOrNull { (tag, _) ->
            tag in tags && (tag !in inPlayer || seen.playerOpen)
        }?.let { return it.second }
        return seen.title?.let { words.titles[it] ?: UNKNOWN }
            ?: seen.route?.let(::route)
            ?: seen.detail?.lowercase()?.replaceFirstChar(Char::uppercase)
            ?: UNKNOWN
    }

    private fun route(path: String): String =
        routes.firstOrNull { path.startsWith(it.first) }?.second ?: "Other page of TIDAL"
}
