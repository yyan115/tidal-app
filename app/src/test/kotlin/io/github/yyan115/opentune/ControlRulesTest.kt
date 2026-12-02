package io.github.yyan115.opentune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Rules for controls. Each of them was broken more than once before it became a rule, and each fails the build now: a sheet with a second way to
 * close it, an action that looks different from one list to the next, and a page whose title is not the name of the row that opens it.
 */
class ControlRulesTest {
    private val sources = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles { file -> file.extension == "kt" }.orEmpty().sortedBy { it.name }

    /** The content of every sheet: the text from the brace that opens the content of an `AppSheet` call to the brace that closes it, with its file. */
    private fun sheets(): List<Pair<String, String>> = sources.flatMap { file ->
        val text = file.readText()
        Regex("""\bAppSheet\(""").findAll(text).filter { !text.substring(maxOf(0, it.range.first - 4), it.range.first).contains("fun") }.mapNotNull { call ->
            val open = text.indexOf('{', text.indexOf(')', call.range.last))
            if (open < 0) return@mapNotNull null
            var depth = 0
            var end = open
            while (end < text.length) {
                if (text[end] == '{') depth++ else if (text[end] == '}' && --depth == 0) break
                end++
            }
            file.name to text.substring(open, end + 1)
        }.toList()
    }

    @Test fun theSheetsAreFound() {
        val found = sheets()
        assertTrue("Found ${found.size} sheets", found.size >= 8)
        assertTrue("The content of a sheet is read to its end", found.all { it.second.length > 80 })
    }

    @Test fun aSheetHasNoButtonThatClosesIt() {
        // A sheet closes by a slide down, a tap outside it or Back. A button that closes it is a second way to do the same thing.
        val wrong = sheets().flatMap { (file, content) ->
            content.lines().filter { line ->
                val closeIcon = line.contains("IconButton(") && line.contains("OpenTuneIcons.Close") && !line.contains("_clear")
                closeIcon || line.contains("R.string.action_close") || line.contains("R.string.action_done")
            }.map { "$file: ${it.trim().take(120)}" }
        }
        assertTrue("These sheets have a button that closes them:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    private fun linesWith(vararg parts: String) = sources.flatMap { file -> file.readLines().filter { line -> parts.all(line::contains) }.map { file.name } }.distinct()

    @Test fun playAndShuffleOfAListAreOneRowOfButtons() {
        // Play and Shuffle above a list of tracks come from the one row of actions, so they have the same place and look on every list.
        assertEquals("Only the row of actions has the Play button of a list", listOf("Components.kt"), linesWith("R.string.action_play"))
        assertEquals("Only the row of actions and the shuffle switch of the player have a Shuffle button",
            listOf("Components.kt", "GalleryPlayer.kt"), linesWith("Button(", "OpenTuneIcons.Shuffle"))
        val rows = sources.sumOf { file -> Regex("""\bTrackList(Actions|Header)\(""").findAll(file.readText()).count() }
        assertTrue("The lists of tracks use the row of actions: $rows uses", rows >= 8)
    }

    @Test fun downloadOfAListIsOneButton() {
        // A download icon that has a name is a control. An icon without a name only decorates a row.
        assertEquals("Only the Download button of a list is a control with the download icon", listOf("DownloadAllButton.kt"), linesWith("Icon(OpenTuneIcons.Download, stringResource("))
        assertTrue("The button has one look", !File("src/main/kotlin/io/github/yyan115/opentune/ui/DownloadAllButton.kt").readText().contains("compact"))
    }

    @Test fun aSectionTitleHasOneAction() {
        // A title with a word as its action and a second control after it mixes two kinds of control for sibling actions.
        val declaration = File("src/main/kotlin/io/github/yyan115/opentune/ui/Components.kt").readLines().single { it.contains("fun SectionTitle(") }
        assertTrue("A section title takes one action and no other control: $declaration", !declaration.contains("trailing"))
    }

    @Test fun aPageOfSettingsIsNamedAfterTheRowThatOpensIt() {
        val titles = Regex("""(\w+)\(R\.string\.(\w+)\)""").findAll(File("src/main/kotlin/io/github/yyan115/opentune/ui/SettingsPages.kt").readLines().first { it.contains("Repeats(R.string.") })
            .associate { it.groupValues[1] to it.groupValues[2] }
        assertTrue("The pages are found: $titles", titles.size >= 4)
        val text = File("src/main/kotlin/io/github/yyan115/opentune/ui/Screens.kt").readText()
        val opened = Regex("""onOpenPage\(SettingsPage\.(\w+)\)""").findAll(text).toList()
        assertTrue("The rows that open a page are found: ${opened.size}", opened.size >= 4)
        val wrong = opened.mapNotNull { call ->
            // The row is the call of SettingRow that ends with this page: the text from the last "item {" before the call.
            val row = text.substring(text.lastIndexOf("item {", call.range.first), call.range.last)
            val page = call.groupValues[1]
            if (row.contains("stringResource(R.string.${titles[page]})")) null else "$page is titled ${titles[page]}, and its row is: ${row.take(140)}"
        }
        assertTrue("These pages have a title that is not the name of their row:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }
}
