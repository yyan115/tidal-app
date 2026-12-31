package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tap outside the screens, on a link of TIDAL or on a notification, asks for one page. The root
 * closes everything that lies over the pages in one place, before that page opens. These rules
 * hold for a sheet, a question or a way in that is added later, whoever remembers that it is open:
 * the root, the model or the app.
 */
class WayInRulesTest {
    private val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }
        .associate { it.name to SourceText.code(it.readText()) }
    private val root = sources.getValue("Root.kt")
    private val model = sources.getValue("MainViewModel.kt")
    private val closing = block(root, "val closeSettings = {") + block(root, "val closeOwn = {") +
        block(root, "val uncover = {")

    /** The text from [start] to the line that ends its block. */
    private fun block(code: String, start: String): String {
        val text = code.substringAfter(start, "")
        assertTrue("\"$start\" is not in the code", text.isNotEmpty())
        val indent = code.substringBefore(start).substringAfterLast('\n').takeWhile { it == ' ' }
        return text.substringBefore("\n$indent}")
    }

    /**
     * What closes in that place: the names that the root sets there, and the fields of the state
     * that the functions of the model empty.
     */
    private val closed: Set<String> =
        Regex("""(\w+) = (?:false|null)""").findAll(closing).map { it.groupValues[1] }.toSet() +
            Regex("""vm\.(\w+)\(\)""").findAll(closing).flatMap { call ->
                Regex("""(\w+) = null""")
                    .findAll(block(model, "fun ${call.groupValues[1]}() {"))
                    .map { "state.${it.groupValues[1]}" }
            }

    /** What the root remembers and does not close, each with the reason. */
    private val stays = mapOf(
        "playlistPosition" to "the place of the song that the menu is about",
        "playerShown" to "how far the full player is open, which follows nowPlaying"
    )

    /** The windows that stay over the page, with what opens them, each with the reason. */
    private val answered = mapOf(
        "OutputStopDialog of outputStopped" to "it says why the sound stopped",
        "TurnOnBitPerfectDialog of state.settings" to "two settings exclude each other",
        "AppDialog of state.questions" to "it offers a newer version, and it is about no page"
    )

    // Fixes the kind (rule): Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
    @Test fun whatTheRootOpensOverThePagesClosesInOnePlace() {
        val opens = Regex(
            """va[rl] (\w+) by (?:rememberAskedTrack\(\)|remember(?:Saveable)? \{\s*""" +
                """(?:mutableStateOf(?:<[^(]*>)?""" +
                """\((?:false|null|initialSettings|initialPlayer)\)|""" +
                """derivedStateOf))"""
        ).findAll(root).map { it.groupValues[1] }.toList()
        assertTrue("What the root remembers is not found: $opens", opens.size > 15)
        assertEquals(
            "A new sheet or question closes in uncover, or it is named here with the reason",
            stays.keys.sorted(),
            opens.filterNot { it in closed }.sorted()
        )
    }

    /** The condition that ends before [end], in an if or in the call of let, or null. */
    private fun condition(code: String, end: Int): String? {
        val text = code.substring(0, end).trimEnd()
        Regex("""([\w.]+)\?\.let$""").find(text)?.let { return it.groupValues[1] }
        if (!text.endsWith(')')) return null
        var depth = 0
        val open = text.indices.reversed().first {
            if (text[it] == ')') depth++
            text[it] == '(' && --depth == 0
        }
        return text.substring(open).takeIf { text.substring(0, open).trimEnd().endsWith("if") }
    }

    /**
     * The windows that the root of [code] draws, each with the names in the conditions around it.
     * A field of the state has its whole name, such as state.credits. A music video is always
     * called, and its first value decides whether there is one.
     */
    private fun windows(code: String): List<Pair<String, Set<String>>> {
        val start = code.indexOf("fun OpenTuneRoot(")
        return Regex("""(?<![\w.])(\w*(?:Dialog|Sheet|Overlay|Popup|Menu)|MusicVideo)\(""")
            .findAll(code, start).filter { it.groupValues[1] != "PlayerSheet" }.map { call ->
                val blocks = ArrayDeque<Int>()
                for (at in start until call.range.first) {
                    if (code[at] == '{') blocks.addLast(at)
                    if (code[at] == '}') blocks.removeLast()
                }
                val value = code.substring(call.range.last + 1).substringBefore(',')
                    .takeIf { call.groupValues[1] == "MusicVideo" }
                val conditions = (blocks + call.range.first).mapNotNull { condition(code, it) } +
                    listOfNotNull(value)
                val names = conditions.flatMap { text ->
                    Regex("""state\.\w+|\b[a-z]\w*""").findAll(text).map { it.value }
                        .filter { it != "null" }
                }
                call.groupValues[1] to names.toSet()
            }.toList()
    }

    private fun left(code: String) = windows(code).filter { (window, names) ->
        names.none { it in closed || "$window of $it" in answered }
    }.map { (window, names) -> "$window of $names" }

    // Fixes the kind (rule): Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
    @Test fun everyWindowOverThePagesClosesWhoeverOpensIt() {
        assertTrue("The windows of the root are not found", windows(root).size > 15)
        assertEquals(
            "A new window closes in uncover, or it is named here with the reason",
            emptyList<String>(),
            left(root)
        )
        val unused = answered.keys -
            windows(root).flatMap { (window, names) -> names.map { "$window of $it" } }.toSet()
        assertEquals("These windows are gone", emptySet<String>(), unused)
    }

    /** The rule sees a window that the model or the app opens, and not only one of the root. */
    @Test fun aNewWindowIsFoundWhereverItsStateIs() {
        val added = mapOf(
            "state.offer?.let { offer -> OfferDialog(offer) }" to "OfferDialog of [state.offer]",
            "if (state.offer != null) OfferSheet()" to "OfferSheet of [state.offer]",
            "offered?.let { AppDialog(it) }" to "AppDialog of [offered]",
            "if (open) {\n AppSheet(onClose) {}\n }" to "AppSheet of [open]"
        )
        for ((window, found) in added) {
            assertEquals(window, listOf(found), left("$root\nfun OpenTuneRoot() {\n$window\n}"))
        }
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

    private fun untold(code: Map<String, String>) = code.flatMap { (file, text) ->
        SourceText.find(text, "\\w*TextField")
            .filterNot { "typing" in it.text || "readOnly = true" in it.text }
            .map { "$file:${it.line}" }
    }

    /** A window with a name half typed stays for a link that arrives late. */
    @Test fun everyTextFieldSaysThatItWasTypedIn() {
        assertEquals(
            "Give the field typing { } to call, so that its window knows",
            emptyList<String>(),
            untold(sources)
        )
    }

    @Test fun aTextFieldThatDoesNotSayItIsFound() {
        val written = mapOf(
            "A.kt" to "OutlinedTextField(name, { name = it })",
            "B.kt" to "OutlinedTextField(name, typing { name = it })",
            "C.kt" to "TextField(chosen, {}, readOnly = true)",
            "D.kt" to "OutlinedSecureTextField(token, Modifier.fillMaxWidth())",
            "E.kt" to "BasicSecureTextField(token, inputTransformation = typingInput())",
            "F.kt" to "val field = rememberTextFieldState()"
        )
        assertEquals(listOf("A.kt:1", "D.kt:1"), untold(written))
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
            "val openRelease: (Release) -> Unit = { release ->",
            "OutputStopDialog("
        )
        val without = ways.filterNot { "uncover()" in block(root, it) }
        assertEquals("These ways in leave something open", emptyList<String>(), without)
        // A link: the model closes what it shows itself, and the root closes what it draws.
        assertTrue("A link closes what the root draws", "state, closeOwn)" in root)
        val arrival = block(sources.getValue("LinkPage.kt"), "fun openWaiting() {")
        assertTrue("A link closes the video", "video = null" in arrival)
        assertTrue("A link closes the credits", "credits = null" in arrival)
    }

    /** What a link names is not known when it is tapped, and it may lead nowhere. */
    @Test fun aLinkClosesNothingBeforeItIsLoaded() {
        val tap = block(root, "LaunchedEffect(link) {")
        assertTrue("uncover()" !in tap && "close()" !in tap)
        val opening = Regex("""\b(closeAll|closeVideo|open)\(""")
        assertEquals(
            null,
            opening.find(block(model, "private suspend fun load(link: TidalLink) {"))
        )
    }
}
