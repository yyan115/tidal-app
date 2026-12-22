package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rules for controls. Each of them was broken more than once before it became a rule, and each
 * fails the build now: a sheet with a second way to close it, an action that looks different from
 * one list to the next, and a page whose title is not the name of the row that opens it.
 */
class ControlRulesTest {
    private val sources = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles { file ->
        file.extension == "kt"
    }.orEmpty().sortedBy { it.name }

    /**
     * The content of every sheet: the text from the brace that opens the content of an `AppSheet`
     * call to the brace that closes it, with its file.
     */
    private fun sheets(): List<Pair<String, String>> = sources.flatMap { file ->
        val text = file.readText()
        Regex("""\bAppSheet\(""").findAll(text).filter {
            !text.substring(maxOf(0, it.range.first - 4), it.range.first).contains("fun")
        }.mapNotNull { call ->
            val open = text.indexOf('{', text.indexOf(')', call.range.last))
            if (open < 0) return@mapNotNull null
            var depth = 0
            var end = open
            while (end < text.length) {
                if (text[end] == '{') {
                    depth++
                } else if (text[end] == '}' && --depth == 0) {
                    break
                }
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
        // A sheet closes by a slide down, a tap outside it or Back. A button that closes it is a
        // second way to do the same thing.
        val wrong = sheets().flatMap { (file, content) ->
            val code = SourceText.code(content)
            val closeIcons = SourceText.find(code, "IconButton", withBlock = true).filter {
                it.squeezed.contains("OpenTuneIcons.Close") && !it.squeezed.contains("_clear")
            }.map { it.toString() }
            val closeWords = listOf(
                "R.string.action_close",
                "R.string.action_done"
            ).filter(code::contains)
            (closeIcons + closeWords).map { "$file: ${it.take(120)}" }
        }
        assertTrue(
            "These sheets have a button that closes them:\n" + wrong.joinToString("\n"),
            wrong.isEmpty()
        )
    }

    /** The files that hold [needle] in their code, whatever the line breaks. */
    private fun filesWith(needle: String) = sources.filter {
        SourceText.holds(SourceText.code(it.readText()), needle)
    }.map { it.name }

    private fun uses(name: String) = sources.sumOf { file ->
        Regex("""(?<!fun )\b$name\(""").findAll(file.readText()).count()
    }

    @Test fun theActionsOfAListOfTracksHaveTwoLooksAndEachHasOnePlace() {
        // A page with a cover, such as an album or a playlist, has the row of Play, Shuffle and
        // Download buttons. A list inside a tab, such as the saved tracks, has its title with small
        // icons. Both come from one component each, so an action looks the same wherever that kind
        // of list is.
        assertEquals(
            "Only the row of actions has the Play button of a list",
            listOf("Components.kt"),
            filesWith("R.string.action_play")
        )
        // A Shuffle icon with a name is a control. The icon of a row of Settings and an icon
        // without a name only decorate.
        val shuffleControls = sources.filter { file ->
            val code = SourceText.squeeze(SourceText.code(file.readText()))
            Regex("""OpenTuneIcons\.Shuffle""").findAll(code).any {
                val start = it.range.first
                !code.startsWith("SettingRow(", start - "SettingRow(".length) &&
                    !code.startsWith("OpenTuneIcons.Shuffle,null", start)
            }
        }.map { it.name }
        assertEquals(
            "The Shuffle icon is a control only in the two components and in the player",
            listOf("Components.kt", "GalleryPlayer.kt"),
            shuffleControls
        )
        assertTrue(
            "The pages with a cover use the row of actions: ${uses("TrackListActions")} uses",
            uses("TrackListActions") >= 5
        )
        assertTrue(
            "The lists inside a tab use the title with icons: ${uses("TrackListTitle")} uses",
            uses("TrackListTitle") >= 2
        )
    }

    // Fixes: Picture in picture icon on the video button
    @Test fun theButtonThatShrinksTheVideoShowsThePictureInPictureIcon() {
        assertTrue(
            "The video button for picture in picture has the picture in picture icon",
            filesWith(
                "OpenTuneIcons.PictureInPicture, stringResource(R.string.video_pip)"
            ) == listOf("VideoPlayer.kt")
        )
    }

    // Fixes: Picture in picture icon on the video button
    @Test fun theFullScreenIconIsOnlyOnAControlThatOpensFullScreen() {
        // A control is the icon with the name that a screen reader says, which comes next.
        val wrong = sources.flatMap { file ->
            val code = SourceText.squeeze(SourceText.code(file.readText()))
            Regex("""OpenTuneIcons\.Fullscreen,stringResource\(R\.string\.(\w+)\)""")
                .findAll(code).map { it.groupValues[1] }.filter { "fullscreen" !in it }
                .map { "${file.name}: $it" }.toList()
        }
        assertTrue("The full screen icon is on controls for other things: $wrong", wrong.isEmpty())
    }

    @Test fun theCountOfAListOfTracksIsNeverAPlainSectionTitle() {
        // A count of tracks with a word as its action beside an icon was two kinds of control for
        // sibling actions. The title with icons replaces it.
        val wrong = filesWith("SectionTitle(pluralStringResource(R.plurals.track_count")
        assertTrue(
            "These lists show their count with a plain section title: $wrong",
            wrong.isEmpty()
        )
    }

    @Test fun downloadOfAListIsOneButton() {
        // A download icon that has a name is a control. An icon without a name only decorates a
        // row.
        assertEquals(
            "Only the Download button of a list is a control with the download icon",
            listOf("DownloadAllButton.kt"),
            filesWith("OpenTuneIcons.Download, stringResource(R.string.album_download_all)")
        )
        // The small form of the button belongs to the title of a list, and only the lists of the
        // Library ask for it.
        assertEquals(listOf("Screens.kt"), filesWith("onTitle = true"))
    }

    @Test fun aSectionTitleHasOneAction() {
        // A title with a word as its action and a second control after it mixes two kinds of
        // control for sibling actions.
        val components = File("src/main/kotlin/io/github/yyan115/opentune/ui/Components.kt")
        val declaration = SourceText.find(
            SourceText.code(components.readText()),
            """fun\s+SectionTitle"""
        ).single().squeezed
        assertTrue(
            "A section title takes one action and no other control: $declaration",
            !declaration.contains("trailing")
        )
    }

    @Test fun aPageOfSettingsIsNamedAfterTheRowThatOpensIt() {
        // Every entry of the enum, up to the semicolon that ends the list.
        val entries = File(
            "src/main/kotlin/io/github/yyan115/opentune/ui/SettingsPages.kt"
        ).readText()
            .substringAfter("enum class SettingsPage").substringAfter('{').substringBefore(';')
        val titles = Regex("""(\w+)\(R\.string\.(\w+)\)""").findAll(SourceText.squeeze(entries))
            .associate { it.groupValues[1] to it.groupValues[2] }
        assertTrue("The pages are found: $titles", titles.size >= 4)
        val text = SourceText.squeeze(
            SourceText.code(
                File("src/main/kotlin/io/github/yyan115/opentune/ui/Screens.kt").readText()
            )
        )
        val opened = Regex("""onOpenPage\(SettingsPage\.(\w+)\)""").findAll(text).toList()
        assertTrue("The rows that open a page are found: ${opened.size}", opened.size >= 4)
        val wrong = opened.mapNotNull { call ->
            // The row is the call of SettingRow that ends with this page: the text from the last
            // "item {" before the call.
            val row = text.substring(text.lastIndexOf("item{", call.range.first), call.range.last)
            val page = call.groupValues[1]
            if (row.contains("stringResource(R.string.${titles[page]})")) {
                null
            } else {
                "$page is titled ${titles[page]}, and its row is: ${row.take(140)}"
            }
        }
        assertTrue(
            "These pages have a title that is not the name of their row:\n" +
                wrong.joinToString("\n"),
            wrong.isEmpty()
        )
    }
}
