package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A read of the library can fail in any work of the app. Every scope that runs such work carries
 * the guard of the library, and a screen reads the library only with a guard of its own.
 */
class LibraryGuardRulesTest {
    private val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
        .associate { it.name to it.readText() }

    /** The text of the call that begins at `(` of [text] at [open]. */
    private fun call(text: String, open: Int): String {
        var depth = 0
        for (place in open until text.length) {
            if (text[place] == '(') depth++
            if (text[place] == ')' && --depth == 0) return text.substring(open, place)
        }
        return text.substring(open)
    }

    // Fixes the kind (rule): App closing at a scan or a download when the library is unreadable
    @Test fun everyScopeOfTheAppCarriesTheGuardOfTheLibrary() {
        val made = sources.flatMap { (name, text) ->
            Regex("""\bCoroutineScope\(""").findAll(text)
                .map { name to call(text, it.range.last) }.toList()
        }
        assertTrue("No scope was found", made.size > 5)
        val bare = made.filterNot { "libraryGuard(" in it.second }.map { it.first }
        assertEquals("Scopes without the guard of the library", emptyList<String>(), bare)
    }

    /** The repair of a damaged library closes its database, and takes the lock of the library. */
    @Test fun theDatabaseOfTheLibraryIsReachedUnderItsLock() {
        val bare = sources.filterKeys { it != "LibraryStore.kt" }.flatMap { (name, text) ->
            text.lines().withIndex()
                .filter { (_, line) ->
                    Regex("""\.(readable|writable)Database\b""").containsMatchIn(line)
                }
                .filterNot { "synchronized(library)" in it.value }
                .map { "$name:${it.index + 1}" }
        }
        assertEquals("The database without the lock of the library", emptyList<String>(), bare)
    }

    // Fixes the kind (rule): App closing at a scan or a download when the library is unreadable
    @Test fun aModelUsesTheScopeOfAndroidOnlyWithTheGuard() {
        val bare = sources.flatMap { (name, text) ->
            text.lines().withIndex()
                .filter { (_, line) -> Regex("""\bviewModelScope\b""").containsMatchIn(line) }
                .filterNot { (number, line) ->
                    line.startsWith("import ") ||
                        "libraryGuard(" in line + text.lines().getOrElse(number + 1) { "" }
                }
                .map { "$name:${it.index + 1}" }
        }
        assertEquals("Work of a model without the guard", emptyList<String>(), bare)
    }
}
