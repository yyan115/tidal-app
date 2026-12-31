package io.github.yyan115.opentune

import org.junit.Assert.assertEquals
import org.junit.Test

/** A gesture asks first and goes where it points, wherever it is added. */
class GestureRulesTest {
    private val sources = screenSources()

    // Fixes the kind (rule): Swipe to the previous song starting the current song again
    @Test fun noSwipeUsesTheStepOfThePreviousButton() {
        val restarting = Regex("""onPrevious = [a-zA-Z]+(::|\.)previous(?![A-Za-z])""")
        assertEquals(
            emptyList<String>(),
            sources.filter { restarting.containsMatchIn(it.value) }.keys.toList()
        )
    }

    // Fixes the kind (rule): Queue emptied without a question by a screen reader on the small player
    @Test fun theQueueIsEmptiedByAStopOnlyAfterTheQuestion() {
        val unasked = sources.filterKeys { it != "MainViewModel.kt" }.flatMap { (name, text) ->
            val lines = text.lines()
            lines.indices.filter { "vm.stopPlayback()" in lines[it] }.filterNot { at ->
                lines.subList(maxOf(0, at - 4), at).any { "DialogConfirm(" in it }
            }.map { "$name:${it + 1}" }
        }
        assertEquals(emptyList<String>(), unasked)
    }
}
