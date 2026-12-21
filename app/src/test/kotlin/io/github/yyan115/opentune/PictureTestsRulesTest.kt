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
            val name = size.name.replaceFirstChar { it.uppercase() } + "ScreenPicturesTest.kt"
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

    @Test fun thePartsOfASizeDrawEveryScreenOnce() {
        val drawn = (0 until ScreenPicturesTest.PARTS).flatMap { part ->
            ScreenPicturesTest.screensOf(part).map { it[0] as String }
        }
        assertEquals((ScreenRegistry.rendered - PictureGaps.screens.keys).sorted(), drawn.sorted())
        for (size in ScreenMatrix.sizes) {
            val name = size.name.replaceFirstChar { it.uppercase() } + "ScreenPicturesTest.kt"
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
            "ScreenMatrix.rows()",
            "ScreenMatrix.Frame(",
            "LayoutRules.problems(compose,case.screen)",
            "Readability.problemsPerWindow(compose)",
            "captureScreenRoboImage(file)"
        ).forEach { assertTrue("ScreenPicturesTest has to call $it", it in text) }
    }
}
