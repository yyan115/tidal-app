package io.github.yyan115.opentune

import io.github.yyan115.opentune.ShownPage.Seen
import io.github.yyan115.opentune.ShownPage.Window
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The page that a run of the Monkey reports is the one that takes the touches. */
class ShownPageTest {
    private val words = ShownPage.Words(
        mapOf("Home" to "Home", "Statistics" to "Settings: Statistics"),
        listOf("Play next" to "Song menu", "Add to playlist" to "Add to playlist")
    )
    private val home = Window(true, setOf("home-list", "page-title", "mini-player"))
    private val player = Window(false, setOf("player-container", "player-title"), setOf("Song 1"))

    private fun name(
        vararg windows: Window,
        title: String? = null,
        route: String? = null,
        detail: String? = null,
        playerOpen: Boolean = false
    ) = ShownPage.name(Seen(windows.toList(), title, route, detail, playerOpen), words)

    @Test fun aPageWithATitleHasTheNameOfItsTitle() {
        assertEquals("Home", name(home, title = "Home"))
        assertEquals("Settings: Statistics", name(home, title = "Statistics"))
        assertEquals(ShownPage.UNKNOWN, name(home, title = "A title that nobody knows"))
    }

    @Test fun aPageOfTidalHasTheNameOfItsKindAndAListOfSongsToo() {
        assertEquals("Artist", name(home, route = "pages/artist"))
        assertEquals("View all", name(home, route = "pages/single-module-page/7/2/1"))
        assertEquals("Other page of TIDAL", name(home, route = "pages/genre_rock"))
        assertEquals("Playlist", name(home, detail = "PLAYLIST"))
        // A title is there only when a page of the app lies over the page of TIDAL.
        assertEquals("Home", name(home, title = "Home", route = "pages/artist"))
        assertEquals(ShownPage.UNKNOWN, name(home))
    }

    @Test fun thePlayerCountsOnlyWhenItFillsTheScreen() {
        assertEquals(ShownPage.PLAYER, name(home, player, title = "Home", playerOpen = true))
        assertEquals("Home", name(home, player, title = "Home"))
        val lyrics = Window(false, setOf("player-container", "lyrics-panel"))
        assertEquals("Lyrics", name(home, lyrics, title = "Home", playerOpen = true))
        assertEquals("Home", name(home, lyrics, title = "Home"))
    }

    @Test fun aSheetOrADialogOverThePageGivesTheName() {
        val menu = Window(false, emptySet(), setOf("Song 1", "Play next", "Add to playlist"))
        assertEquals("Song menu", name(home, menu, title = "Home"))
        assertEquals("Song menu", name(home, player, menu, title = "Home", playerOpen = true))
        val add = Window(false, emptySet(), setOf("Add to playlist", "New playlist"))
        assertEquals("Add to playlist", name(home, add, title = "Home"))
        val other = Window(false, emptySet(), setOf("Copy", "Paste"))
        assertEquals("Other sheet", name(home, other, title = "Home"))
        val queue = Window(false, setOf("queue-sheet"), setOf("Song 1"))
        assertEquals("Queue", name(home, player, queue, title = "Home", playerOpen = true))
        val dialog = Window(false, setOf("app-dialog"), setOf("Remove"))
        assertEquals("Dialog", name(home, queue, dialog, title = "Home"))
        // A window without a text is the handle of a text field or a sheet that is on its way out.
        assertEquals("Home", name(home, Window(false, emptySet()), title = "Home"))
    }

    @Test fun aVideoAndTheFirstScreensHaveNamesOfTheirOwn() {
        assertEquals("Video", name(Window(true, setOf("video-player", "page-title"))))
        assertEquals("Welcome", name(Window(true, setOf("welcome"))))
        assertEquals("Permissions at the start", name(Window(true, setOf("setup"))))
    }

    @Test fun everyTagThatNamesAPageIsInTheApp() {
        val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .joinToString("\n") { it.readText() }
        assertEquals(
            "These tags are not in the app any more, so their pages would have no name",
            emptyList<String>(),
            ShownPage.tags.filter { "testTag(\"$it\")" !in sources }
        )
    }
}
