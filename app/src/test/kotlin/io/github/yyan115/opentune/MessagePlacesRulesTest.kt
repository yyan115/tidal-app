package io.github.yyan115.opentune

import org.junit.Assert.assertEquals
import org.junit.Test

/** Every place that covers the screen shows the messages, also one that is added later. */
class MessagePlacesRulesTest {
    private val sources = screenSources()

    /** The files that hold [sign] without [needed]. */
    private fun without(sign: Regex, needed: String) = sources.filter { (name, text) ->
        sign.containsMatchIn(text) && needed !in text && name != "Windows.kt"
    }.keys

    // Fixes the kind (rule): Messages hidden behind the full player and behind sheets
    @Test fun everyWindowThatCoversTheScreenShowsTheMessages() {
        val windows = Regex("""(?<![A-Za-z])(ModalBottomSheet|Dialog)\(""")
        assertEquals(emptySet<String>(), without(windows, "MessagesInWindow("))
    }

    // Fixes the kind (rule): Failed sign-in on the first screen without a message
    @Test fun everyScreenOfTheFirstStartShowsTheMessages() {
        val root = sources.getValue("Root.kt")
        val screens = listOf("WelcomeScreen(onSignIn", "SetupScreen(state")
        val bare = screens.filterNot { "FirstScreen {" in root.substringBefore(it).takeLast(40) }
        assertEquals(emptyList<String>(), bare)
    }
}
