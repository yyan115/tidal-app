package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of a device test prepare the app: a fake TIDAL has to be in place before the screen
 * starts. JUnit runs rules of the same order in an order that it does not promise, so a test of two
 * such rules passes on one run and fails on the next. Every rule of a class has an order of its
 * own.
 */
class DeviceTestRuleOrderTest {
    // The rules are looked for in the text without whitespace, so that the order may stand on a
    // line of its own.
    private val rule = Regex("""@get:Rule(?:\(order=(-?\d+)\))?""")

    @Test fun noTwoRulesOfADeviceTestShareAnOrder() {
        val files = File("src/androidTest/kotlin").walkTopDown().filter {
            it.extension == "kt"
        }.toList()
        assertTrue("Only ${files.size} files found", files.size >= 100)
        val shared = files.mapNotNull { file ->
            // A rule without an order has the order -1.
            val orders = rule.findAll(SourceText.squeeze(file.readText())).map {
                it.groupValues[1].ifEmpty { "-1" }.toInt()
            }.toList()
            orders.groupingBy { it }.eachCount().filter {
                it.value > 1
            }.keys.takeIf { it.isNotEmpty() }?.let { "${file.name}: $it" }
        }
        assertTrue("These classes have rules that share an order: $shared", shared.isEmpty())
    }

    /**
     * The rule of the screen closes its screen at its end, and a keyboard that is closed after that
     * closes over what comes next. So the rule that closes the keyboard stands inside it.
     */
    @Test fun theKeyboardClosesWhileTheScreenOfItsTestIsThere() {
        val field = Regex("""@get:Rule(?:\(order=(-?\d+)\))?val\w+=(\w+)""")
        val outside = File("src/androidTest/kotlin").walkTopDown().filter {
            it.extension == "kt"
        }.filter { file ->
            val orders = field.findAll(SourceText.squeeze(file.readText())).associate {
                it.groupValues[2] to it.groupValues[1].ifEmpty { "-1" }.toInt()
            }
            val screen = orders.entries.firstOrNull { it.key.endsWith("ComposeRule") }?.value
            val keyboard = orders["ClosedKeyboard"]
            screen != null && keyboard != null && keyboard <= screen
        }.map { it.name }.toList()
        assertTrue("These tests close the keyboard after their screen: $outside", outside.isEmpty())
    }

    /**
     * A screen that ends under an open keyboard lets the keyboard take the Back key of the next
     * test.
     */
    @Test fun everyDeviceTestThatTypesClosesTheKeyboard() {
        val typing = File("src/androidTest/kotlin").walkTopDown().filter {
            it.extension == "kt" &&
                Regex("""\.performText(Input|Replacement)\(""").containsMatchIn(it.readText())
        }.toList()
        assertTrue("Only ${typing.size} tests that type found", typing.size >= 5)
        val open = typing.filter { "ClosedKeyboard()" !in it.readText() }.map { it.name }
        assertTrue("These tests leave the keyboard open: $open", open.isEmpty())
    }
}
