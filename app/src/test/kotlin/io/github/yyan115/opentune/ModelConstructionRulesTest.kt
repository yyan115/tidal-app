package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The main model starts to listen to the player as the last step of its construction. The player
 * answers on the main thread. A model that a test makes on a thread of its own was still being
 * built when an answer arrived, and the answer found properties without a value.
 */
class ModelConstructionRulesTest {
    private val code =
        File("src/main/kotlin/io/github/yyan115/opentune/ui/MainViewModel.kt").readText()

    @Test fun theModelConnectsInTheLastBlockOfItsClass() {
        val blocks = Regex("""(?m)^    init \{""").findAll(code).toList()
        assertEquals("The class has one init block", 1, blocks.size)
        assertEquals(
            "Nothing of the class stands after the block that connects",
            "init {\n        connect()\n    }\n}",
            code.substring(blocks.single().range.first).trim()
        )
    }

    @Test fun nothingListensToThePlayerBeforeThatBlock() {
        val connect = code.indexOf("    private fun connect() {")
        assertTrue("The function that connects is there", connect > 0)
        val before = code.substring(0, connect)
        assertTrue(
            "The listener of the player is added by connect() only",
            "controllerFuture.addListener(" !in before
        )
    }
}
