package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The accessibility checks are switched on in one place, AccessibilityChecks, which LayoutRules
 * calls. A device test that shows the screens of the catalog has to ask LayoutRules for the
 * problems of the screen, so a screen test that is added later is checked as well.
 */
class AccessibilityChecksRulesTest {
    private val folder = File("src/androidTest/kotlin/io/github/yyan115/opentune")
    private val shared = File("src/sharedTest/kotlin/io/github/yyan115/opentune")
    private val pictures = File("src/test/kotlin/io/github/yyan115/opentune/pictures")
    private val tests = listOf(folder, shared, pictures).flatMap {
        it.walkTopDown().filter { file -> file.extension == "kt" }.toList()
    }

    private fun text(name: String) = SourceText.squeeze(File(shared, name).readText())

    /**
     * A device test that renders the cases of the catalog is a screen test. A test that takes one
     * case out of the catalog for a check of its own is none: the screen tests show that case too.
     */
    private val everyCase =
        Regex("""ScreenCatalog\.cases\(\)(?!\.(first|firstOrNull|single|find)\b)""")
    private val screenTests = tests.filter { file ->
        file.name !in setOf("ScreenCatalog.kt", "ScreenCatalogTest.kt", "ScreenMatrix.kt") &&
            SourceText.squeeze(file.readText()).let {
                everyCase.containsMatchIn(it) && (".content(" in it || "ScreenMatrix.Frame(" in it)
            }
    }

    @Test fun theScreenTestsAreFound() {
        assertTrue("Found ${screenTests.map { it.name }}", screenTests.isNotEmpty())
        assertTrue(
            "ScreenMatrixTest and the picture tests are among them",
            screenTests.map { it.name }.containsAll(
                listOf("ScreenMatrixTest.kt", "ScreenPicturesTest.kt")
            )
        )
    }

    @Test fun everyScreenTestAsksTheLayoutRulesForTheProblemsOfItsScreen() {
        val without = screenTests.filter { file ->
            val code = SourceText.squeeze(file.readText())
            listOf(
                "LayoutRules.problems(compose,case.screen)",
                "LayoutRules.problems(compose,case.screen,tree)",
                "AccessibilityChecks.problems(compose,",
                "AccessibilityChecks.findings(compose)"
            ).none { it in code }
        }.map { it.name }
        assertTrue(
            "These screen tests do not run the accessibility checks on the screen they show: " +
                "$without",
            without.isEmpty()
        )
    }

    @Test fun theLayoutRulesRunTheAccessibilityChecks() {
        assertTrue(
            "LayoutRules.problems has to call AccessibilityChecks.problems",
            "AccessibilityChecks.problems(compose,screen)" in text("LayoutRules.kt")
        )
    }

    /** Without the rule the checks read nothing on the build machine, and every screen passes. */
    @Test fun everyTestOfTheBuildMachineThatAsksForTheChecksLetsThemReadTheScreen() {
        val asks = Regex("""(?<!")(LayoutRules\.problems|AccessibilityChecks\.\w+)\(compose""")
        val asking = File("src/test/kotlin").walkTopDown().filter {
            it.extension == "kt" && asks.containsMatchIn(it.readText())
        }.toList()
        assertTrue(
            "The picture tests are among them, found ${asking.map { it.name }}",
            asking.any { it.name == "ScreenPicturesTest.kt" }
        )
        val without = asking.filterNot { "= ChecksOnTheBuildMachine()" in it.readText() }
        assertTrue("These tests do not have the rule: $without", without.isEmpty())
    }

    @Test fun theChecksAreSwitchedOnInOnePlaceOnly() {
        val users = tests.filter {
            val code = it.readText()
            "enableAccessibilityChecks(" in code || "tryPerformAccessibilityChecks(" in code
        }.map { it.name }
        assertTrue(
            "Only AccessibilityChecks switches the checks on, found $users",
            users == listOf("AccessibilityChecks.kt")
        )
    }
}
