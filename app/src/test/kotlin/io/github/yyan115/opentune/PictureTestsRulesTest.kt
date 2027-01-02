package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.pictures.PictureGaps
import io.github.yyan115.opentune.pictures.ScreenPicturesTest
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picture tests of the build machine draw the screens of the catalog on the rows of the matrix
 * that the device tests run, and hold each picture to the same rules. These tests fail when a size
 * of the matrix has no picture test, or when the picture tests stop asking for the rules.
 */
@UnstableApi
class PictureTestsRulesTest {
    private val folder = File("src/test/kotlin/io/github/yyan115/opentune/pictures")

    private fun code(name: String) = SourceText.squeeze(File(folder, name).readText())

    @Test fun everySizeOfTheMatrixHasAPictureTestWithTheWindowOfThatSize() {
        for (size in ScreenMatrix.sizes) {
            val name = nameOf(size)
            assertTrue(
                "No picture test for the ${size.name} screen: $name",
                File(folder, name).exists()
            )
            val text = code(name)
            assertTrue(
                "$name has to name the window of the size",
                "w${size.width}dp-h${size.height}dp" in text
            )
            assertTrue(
                "$name has to name the size",
                "ScreenPicturesTest(screen,\"${size.name}\")" in text
            )
        }
    }

    private fun nameOf(size: ScreenMatrix.Size) =
        size.name.replaceFirstChar { it.uppercase() } + "ScreenPicturesTest.kt"

    /**
     * The night draws the phone and the tablet on their side as well. The small phone is left out,
     * because a screen of 320 dp in height has less room than any phone that is sold.
     */
    @Test fun aPhoneAndATabletAreDrawnOnTheirSideInEveryPart() {
        val text = code("TurnedScreenPicturesTest.kt")
        for (size in ScreenMatrix.turnedSizes.filter { it.name != "turned small" }) {
            val window = "w${size.width}dp-h${size.height}dp-land-"
            val classes = text.split("@Config(").drop(1).filter { window in it }
            assertEquals("The classes of the ${size.name} screen", 3, classes.size)
            classes.forEachIndexed { part, of ->
                assertTrue("Part $part of ${size.name}", "screensOf($part)" in of)
                assertTrue(
                    "Part $part of ${size.name} names its size",
                    SourceText.squeeze("ScreenPicturesTest(screen, \"${size.name}\")") in of
                )
            }
        }
    }

    @Test fun thePartsOfASizeDrawEveryScreenOnce() {
        val drawn = (0 until ScreenPicturesTest.PARTS).flatMap { part ->
            ScreenPicturesTest.screensOf(part).map { it[0] as String }
        }
        assertEquals((ScreenRegistry.rendered - PictureGaps.screens.keys).sorted(), drawn.sorted())
        for (size in ScreenMatrix.sizes) {
            val name = nameOf(size)
            val text = code(name)
            for (part in 0 until ScreenPicturesTest.PARTS) {
                assertTrue("$name has no class for part $part", "screensOf($part)" in text)
            }
        }
    }

    @Test fun theScreensThatAreNotDrawnAreInTheRegistryAndTheListDoesNotGrow() {
        val gaps = io.github.yyan115.opentune.pictures.PictureGaps.screens
        assertTrue(
            "Every gap names a screen of the registry",
            ScreenRegistry.rendered.containsAll(gaps.keys)
        )
        assertTrue("The list of screens that are not drawn may only shrink: $gaps", gaps.size <= 3)
    }

    @Test fun thePictureTestsDrawTheCatalogOnTheMatrixAndAskForTheRules() {
        val text = code("ScreenPicturesTest.kt")
        listOf(
            "ScreenCatalog.cases()",
            "ScreenMatrix.rows(turned = turned)",
            "ScreenMatrix.Frame(",
            "LayoutRules.problems(compose,case.screen)",
            "Readability.problemsPerWindow(compose)",
            "captureScreenRoboImage(file)"
        ).forEach {
            assertTrue("ScreenPicturesTest has to call $it", SourceText.squeeze(it) in text)
        }
    }

    /**
     * A picture that differs from run to run hides a change and blames the wrong pull request. The
     * picture tests fix what the machine gives, and draw each state again after the work in the
     * background.
     */
    @Test fun thePictureTestsHoldBackWhatWouldMakeAPictureDifferFromRunToRun() {
        val text = code("ScreenPicturesTest.kt")
        listOf(
            "TimeZone.setDefault(TimeZone.getTimeZone(\"UTC\"))",
            "Locale.setDefault(Locale.US)",
            "background.hold() for (case in ScreenCatalog.cases()",
            "background.change(file)?.let { failures +="
        ).forEach {
            assertTrue("ScreenPicturesTest has to call $it", SourceText.squeeze(it) in text)
        }
        // The run of the base draws without the checks, so they must not come before a picture.
        val drawn = text.substringAfter("show(shown,Shown(case,row,")
        assertTrue(
            "The checks read the screen before its picture is drawn",
            drawn.indexOf("captureScreenRoboImage(file)") in 0..<drawn.indexOf("problemsOf(case)")
        )
        assertTrue(
            "A picture that depends on the phone belongs to the device tests",
            "deviceCases" !in text
        )
    }

    /**
     * A screen that shows the time or a random number is another one in every run. The places that
     * read them are listed here with what they use them for, and none of them is on a picture.
     */
    @Test fun theScreensReadTheClockOnlyWhereItIsListed() {
        val reads = Regex(
            """currentTimeMillis\(|elapsedRealtime\(|uptimeMillis\(|nanoTime\(|\bDate\(\)|""" +
                """\.now\(|Calendar\.getInstance|\bRandom\b|\.shuffled\(\)|randomUUID"""
        )
        val listed = mapOf(
            // How long the load of a cover took, for the debug log.
            "Components.kt" to 3,
            // The name of the file that the log is saved as.
            "DebugLogPage.kt" to 1,
            // How long the lyrics stay where a finger moved them.
            "LyricsPanel.kt" to 2,
            // The minutes that a running sleep timer has left.
            "PlayerSheets.kt" to 1,
            // AvoidRepeatsPage hands the time to AvoidRepeatsContent, which draws it.
            "SettingsPages.kt" to 2
        )
        val found = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles().orEmpty()
            .filter { it.extension == "kt" && !it.name.endsWith("ViewModel.kt") }
            .associate { it.name to reads.findAll(SourceText.code(it.readText())).count() }
            .filterValues { it > 0 }
        assertEquals(
            "Give the time to the part that draws, or list the place with its use",
            listed,
            found
        )
    }
}
