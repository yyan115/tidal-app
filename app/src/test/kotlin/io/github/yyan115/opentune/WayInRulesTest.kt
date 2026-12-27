package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tap outside the screens, on a link of TIDAL or on a notification, asks for one page. The root
 * closes everything that lies over the pages in one place, before that page opens. These rules
 * hold for a sheet, a question or a way in that is added later.
 */
class WayInRulesTest {
    private val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }
        .associate { it.name to SourceText.code(it.readText()) }
    private val root = sources.getValue("Root.kt")
    private val closing = block("val closeSettings = {") + block("val uncover = {")

    /** The text from [start] to the line that ends its block. */
    private fun block(start: String): String {
        val text = root.substringAfter(start, "")
        assertTrue("\"$start\" is not in the root", text.isNotEmpty())
        val indent = root.substringBefore(start).substringAfterLast('\n').takeWhile { it == ' ' }
        return text.substringBefore("\n$indent}")
    }

    /** What the root remembers and does not close, each with the reason. */
    private val stays = mapOf(
        "playlistPosition" to "the place of the song that the menu is about",
        "playerShown" to "how far the full player is open, which follows nowPlaying"
    )

    // Fixes the kind (rule): Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
    @Test fun whatTheRootOpensOverThePagesClosesInOnePlace() {
        val opens = Regex(
            """va[rl] (\w+) by remember(?:Saveable)? \{\s*(?:mutableStateOf(?:<[^(]*>)?\(""" +
                """(?:false|null|initialSettings|initialPlayer)\)|derivedStateOf)"""
        ).findAll(root).map { it.groupValues[1] }.toList()
        assertTrue("What the root remembers is not found: $opens", opens.size > 15)
        assertEquals(
            "A new sheet or question closes in uncover, or it is named here with the reason",
            stays.keys.sorted(),
            opens.filterNot { Regex("\\b$it = ").containsMatchIn(closing) }.sorted()
        )
        assertTrue("A music video closes", "vm.closeVideo()" in closing)
        assertTrue("The credits close", "vm.dismissCredits()" in closing)
    }

    /** The windows of Compose that the app draws, each with the way in which a tap closes it. */
    private val drawn = mapOf(
        "AppDialog.kt BasicAlertDialog" to "the dialog of the app says that it is open",
        "AppSheet.kt ModalBottomSheet" to "the sheet of the app says that it is open",
        "AppMenu.kt DropdownMenu" to "the menu of the app says that it is open",
        "GalleryPlayer.kt Dialog" to "the full player, which the root closes",
        "PlayerSheets.kt ExposedDropdownMenu" to "it lies in a sheet and closes with it"
    )

    /** The files of [code] with each window of Compose that they draw. */
    private fun composeWindows(code: Map<String, String>): Set<String> {
        val call = Regex(
            """(?<![A-Za-z0-9_])(Dialog|BasicAlertDialog|AlertDialog|AlertDialog\.Builder""" +
                """|ModalBottomSheet|DropdownMenu|ExposedDropdownMenu|Popup|DatePickerDialog""" +
                """|TimePickerDialog)\s*\("""
        )
        return code.flatMap { (file, text) ->
            call.findAll(text).map { "$file ${it.groupValues[1]}" }
        }.toSet()
    }

    // Fixes the kind (rule): Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
    @Test fun everyWindowOfTheAppClosesForATapWhoeverDrawsIt() {
        assertEquals(
            "A new window is an AppDialog, an AppSheet or an AppMenu, or it is named here",
            drawn.keys.sorted(),
            composeWindows(sources).sorted()
        )
        val wrappers = listOf("AppDialog.kt", "AppSheet.kt", "AppMenu.kt")
        assertEquals(
            "These do not say that they are open",
            emptyList<String>(),
            wrappers.filterNot { "rememberWindow(" in sources.getValue(it) }
        )
        val staying = sources.mapValues { (_, text) -> text.split("stays = true").size - 1 }
        assertEquals(
            "Only a dialog that the app opens by itself stays, as named above",
            mapOf("OutputStopDialog.kt" to 1, "Root.kt" to 2),
            staying.filterValues { it > 0 }
        )
    }

    @Test fun aNewWindowOfComposeIsFound() {
        val added = mapOf(
            "A.kt" to "DropdownMenu(open, close) {}",
            "B.kt" to "androidx.compose.material3.AlertDialog(onDismissRequest = {})",
            "C.kt" to "fun NameDialog() { MyDialog() }"
        )
        assertEquals(setOf("A.kt DropdownMenu", "B.kt AlertDialog"), composeWindows(added))
    }

    @Test fun everyWayInClosesWhatLiesOverThePages() {
        val ways = listOf(
            "LaunchedEffect(showDownloadQueue) {",
            "LaunchedEffect(showPlayer, state.playback.known) {",
            "LaunchedEffect(link, firstScreens) {",
            "val openRelease: (Release) -> Unit = { release ->",
            "OutputStopDialog("
        )
        val without = ways.filterNot { "uncover()" in block(it) }
        assertEquals("These ways in leave something open", emptyList<String>(), without)
    }
}
