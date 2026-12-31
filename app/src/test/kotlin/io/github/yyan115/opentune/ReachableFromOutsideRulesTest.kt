package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Another app can send any data to a screen or a service that is open to it. Before Android 13 the
 * first read of one value reads all of them and throws for a class that this app does not have.
 */
class ReachableFromOutsideRulesTest {
    // Fixes the kind (rule): Crash when another app opens OpenTune with data that cannot be read
    @Test fun everyEntryThatAnotherAppReachesDropsWhatCannotBeReadFirst() {
        val sources = File("src/main/kotlin/io/github/yyan115/opentune")
        val entries = listOf(
            "MainActivity.kt" to "fun onCreate(",
            "MainActivity.kt" to "fun onNewIntent(",
            "playback/PlaybackService.kt" to "fun onStartCommand("
        )
        // The call stands before anything else, with a comment above it at most.
        val unguarded = entries.filterNot { (file, entry) ->
            val body = File(sources, file).readText().substringAfter(entry, "").lineSequence()
            val first = body.drop(1).firstOrNull { !it.trim().startsWith("//") }.orEmpty()
            "dropUnreadableExtras()" in first
        }
        assertEquals(emptyList<Pair<String, String>>(), unguarded)
    }
}
