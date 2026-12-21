package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One component draws every search field of the app, so that the fields cannot drift apart. */
class SearchFieldRulesTest {
    private val sources = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles { f ->
        f.extension == "kt"
    }.orEmpty().sortedBy { it.name }

    @Test fun theSourcesAreFound() {
        assertTrue("Found ${sources.size} files", sources.size > 20)
    }

    @Test fun noScreenBuildsASearchFieldOfItsOwn() {
        val own = sources.filter { it.name != "Components.kt" }.filter { file ->
            val text = file.readText()
            Regex("""OutlinedTextField\(""").findAll(text).any {
                // The icon of a search field stands inside the call, within a few lines.
                "OpenTuneIcons.Search" in
                    text.substring(it.range.last, minOf(text.length, it.range.last + 900))
            }
        }.map { it.name }
        assertEquals("These files draw a search field themselves", emptyList<String>(), own)
    }

    @Test fun theFourPlacesCallTheSharedField() {
        val calls = sources.associate {
            it.name to
                Regex("""SearchField\(""").findAll(it.readText()).count()
        }
        assertEquals("The Search tab and the Library", 2, calls["Screens.kt"])
        assertEquals("The On device page", 1, calls["OnDeviceScreen.kt"])
        assertEquals("The sheet for adding songs", 1, calls["PlaylistViews.kt"])
        assertEquals(
            "The definition",
            1,
            sources.sumOf {
                Regex("""fun SearchField\(""").findAll(it.readText()).count()
            }
        )
    }

    @Test fun theFieldKeepsOneLookAndOneName() {
        val field = sources.first { it.name == "Components.kt" }.readText().let {
            it.substring(it.indexOf("fun SearchField("), it.indexOf("fun SigningIn("))
        }
        assertTrue("The search key of the keyboard", "ImeAction.Search" in field)
        assertTrue("The button that clears shows for every text", "value.isNotEmpty()" in field)
        assertTrue("One name for the button", "R.string.search_clear" in field)
        assertTrue("The icons have their own size", "Modifier.size" !in field)
    }
}
