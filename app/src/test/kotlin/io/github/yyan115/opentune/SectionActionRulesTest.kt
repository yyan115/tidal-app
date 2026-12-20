package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only an action that opens a page carries an arrow, and the call says so. */
class SectionActionRulesTest {
    private val sources = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles { f ->
        f.extension ==
            "kt"
    }.orEmpty()

    private val calls = sources.flatMap { file ->
        SourceText.find(SourceText.code(file.readText()), "(?<!fun )SectionTitle").map {
            Triple(file.name, it.line, it.squeezed)
        }
    }

    @Test fun theCallsAreFound() {
        assertTrue("Found ${calls.size} calls", calls.size > 15)
    }

    @Test fun everyViewAllHasAnArrow() {
        val wrong = calls.filter {
            it.third.contains("action_view_all") &&
                !it.third.contains("arrow=true")
        }
        assertTrue("These calls open a page and need arrow = true: $wrong", wrong.isEmpty())
    }

    @Test fun noOtherActionHasAnArrow() {
        val wrong = calls.filter {
            !it.third.contains("action_view_all") &&
                it.third.contains("arrow=true")
        }
        assertTrue(
            "These actions open no page and must not carry an arrow: $wrong",
            wrong.isEmpty()
        )
    }
}
