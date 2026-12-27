package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.OpenPages
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.ReleasePage
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The order of the pages that are open, for every way in which they open, close and load. */
class OpenPagesTest {
    private fun release(id: String, title: String = "Playlist $id") =
        Release(id, title, "", type = ReleaseType.PLAYLIST)
    private fun song(number: Int) = Track("$number", "Song $number", "Artist")

    /** The names of the pages from the first to the one that is shown. */
    private fun OpenPages.names() = list.map {
        when (it) {
            is PageRoute -> it.path
            is ReleasePage -> it.release.id
        }
    }

    /**
     * A list of names is moved in the same way as the pages. What opened last is shown, and Back
     * shows what was there before, for thousands of ways through the app.
     */
    @Test fun whatOpenedLastIsShownAndBackGoesTheSameWay() {
        val random = Random(20_261_226)
        repeat(2_000) { walk ->
            var pages = OpenPages()
            val expected = mutableListOf<String>()
            val steps = mutableListOf<String>()
            repeat(random.nextInt(1, 30)) {
                val name = "${random.nextInt(4)}"
                val step = random.nextInt(10)
                when {
                    step < 3 -> {
                        pages = pages.open(PageRoute("page$name"))
                        if (expected.lastOrNull() != "page$name") expected += "page$name"
                        steps += "page $name"
                    }

                    step < 6 -> {
                        pages = pages.open(release(name))
                        if (expected.lastOrNull() != name) expected += name
                        steps += "playlist $name"
                    }

                    step < 9 -> {
                        pages = pages.back()
                        expected.removeLastOrNull()
                        steps += "back"
                    }

                    else -> {
                        pages = pages.without(name)
                        expected.removeAll { it == name }
                        // The same page below and above it is one page now.
                        for (place in expected.lastIndex downTo 1) {
                            if (expected[place] == expected[place - 1]) expected.removeAt(place)
                        }
                        steps += "delete $name"
                    }
                }
                assertEquals("Walk $walk: $steps", expected, pages.names())
            }
        }
    }

    /**
     * What a screen remembers is kept under the number of its page. So a page has its number for as
     * long as it is open, whatever closes below it, and no other page ever gets the same one.
     */
    @Test fun everyPageKeepsANumberOfItsOwn() {
        val random = Random(20_261_227)
        repeat(2_000) { walk ->
            var pages = OpenPages()
            val names = HashMap<Int, String>()
            val steps = mutableListOf<String>()
            repeat(random.nextInt(1, 30)) {
                val name = "${random.nextInt(4)}"
                val before = pages.entries.lastOrNull()
                val step = random.nextInt(10)
                val (what, after) = when (step) {
                    0, 1, 2 -> "page $name" to pages.open(PageRoute(name))
                    3, 4, 5 -> "playlist $name" to pages.open(release(name))
                    6 -> "back" to pages.back()
                    7 -> "close all" to pages.none()
                    else -> "delete $name" to pages.without(name)
                }
                pages = after
                steps += what
                val way = "Walk $walk: $steps"
                val numbers = pages.entries.map { it.number }
                assertEquals(way, numbers.distinct().sorted(), numbers)
                for ((number, page) in pages.entries) {
                    assertEquals(way, names.getOrPut(number) { page.key }, page.key)
                }
                val deleted = before?.page?.key == release(name).let(::ReleasePage).key
                if (step >= 8 && !deleted) {
                    assertEquals("$way: the page on the screen", before, pages.entries.lastOrNull())
                }
            }
        }
    }

    @Test fun aPlaylistKeepsItsSongsWhileOthersOpenAndCloseOverIt() {
        val songs = List(3, ::song)
        val loaded = OpenPages().open(release("a")).change("a") { it.copy(tracks = songs) }
        val over = loaded.open(PageRoute("artist")).open(release("b")).change("b") {
            it.copy(loading = true)
        }
        assertEquals(songs, over.of("a")?.tracks)
        assertEquals("The one that opened last", "b", over.release?.release?.id)
        val back = over.back().back()
        assertEquals(loaded.entries, back.entries)
        assertEquals("The songs are not copied", true, back.release?.tracks === songs)
    }

    @Test fun theSamePlaylistInTwoPlacesHasTheSameSongsInBoth() {
        val songs = List(3, ::song)
        val pages = OpenPages().open(release("a")).change("a") { it.copy(tracks = songs) }
            .open(PageRoute("artist")).open(release("a"))
        assertEquals("The songs are there at once", songs, pages.release?.tracks)
        val renamed = pages.change("a") { it.copy(release = release("a", "New name")) }
        val titles = renamed.list.filterIsInstance<ReleasePage>().map { it.release.title }
        assertEquals(listOf("New name", "New name"), titles)
        assertEquals("Each release once", 1, renamed.releases.size)
    }

    @Test fun aLateAnswerForAClosedPlaylistOpensNothing() {
        val pages = OpenPages().open(PageRoute("artist"))
        assertSame(pages, pages.change("a") { it.copy(tracks = List(3, ::song)) })
    }
}
