package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A song that sits in the queue is a copy from the time it was queued. A download that finishes later is in the saved record and not in the copy,
 * so a screen that reads the copy shows an old state. Screens read the saved record through `playingTrack` and `current`.
 */
class StaleCopyRulesTest {
    private val sources = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles { f ->
        f.extension ==
            "kt" &&
            f.name !in setOf("MainViewModel.kt", "CurrentTrack.kt")
    }.orEmpty()

    // A use of the copy that the rule allows is its id and a test for null, wherever the line breaks.
    private val copy =
        Regex("""playback\.track\b(?!\s*\?\s*\.\s*id|\s*(?:!=|==)\s*null)""")
    private val bypass =
        Regex("""val\s+player\s*=\s*state\.playback\s*;?\s*val\s+track\s*=\s*player\.track""")

    @Test fun screensDoNotReadTheCopyOfTheTrackInTheQueue() {
        val wrong = sources.flatMap { file ->
            val code = SourceText.code(file.readText())
            copy.findAll(code).map {
                val line = SourceText.lineAt(code, it.range.first)
                "${file.name}:$line: ${code.lines()[line - 1].trim()}"
            }.toList()
        }
        assertTrue(
            "Read the saved record with playingTrack or current(track), and use the copy only for its id: $wrong",
            wrong.isEmpty()
        )
    }

    @Test fun thePlayerDoesNotTakeTheTrackFromThePlaybackStateByAnotherName() {
        val wrong = sources.flatMap { file ->
            val code = SourceText.code(file.readText())
            bypass.findAll(code).map {
                "${file.name}:${SourceText.lineAt(code, it.range.first)}"
            }.toList()
        }
        assertTrue("These lines read the copy: $wrong", wrong.isEmpty())
    }
}
