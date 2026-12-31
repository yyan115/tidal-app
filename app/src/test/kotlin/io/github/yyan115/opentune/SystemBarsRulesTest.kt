package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The system draws a bar of its own behind the three buttons, and a veil over it where the app lets
 * it. The activity, every sheet and every pop-up clear that veil, so that the strip has the colour
 * of the screen on every version of Android. Controls and labels keep clear of the bars at every
 * edge of the screen.
 */
class SystemBarsRulesTest {
    private val ui = File("src/main/kotlin/io/github/yyan115/opentune")
    private val screens = ui.walkTopDown().filter { it.extension == "kt" }.toList()

    @Test fun everySheetIsMadeByTheOneHelperThatClearsTheBar() {
        val wrong = screens.filter { it.name != "AppSheet.kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                if (Regex("""(?<![A-Za-z])ModalBottomSheet\(""").containsMatchIn(line) &&
                    !line.trimStart().startsWith("//")
                ) {
                    "${file.name}:${i + 1}"
                } else {
                    null
                }
            }
        }
        assertTrue(
            "Use AppSheet, which clears the veil behind the buttons: $wrong",
            wrong.isEmpty()
        )
    }

    @Test fun everyPopUpIsMadeByTheOneHelperThatClearsTheBar() {
        val wrong = screens.filter {
            it.name != "AppDialog.kt" && it.name != "GalleryPlayer.kt"
        }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                if (Regex(
                        """(?<![A-Za-z])(BasicAlertDialog|AlertDialog|Dialog)\("""
                    ).containsMatchIn(line) && !line.trimStart().startsWith("//") &&
                    !line.contains("fun ")
                ) {
                    "${file.name}:${i + 1}: ${line.trim()}"
                } else {
                    null
                }
            }
        }
        assertTrue(
            "Use AppDialog, which clears the veil behind the buttons: $wrong",
            wrong.isEmpty()
        )
    }

    /**
     * The status bar can end above the camera, so a screen that keeps clear of the bar alone lets
     * the camera cover its top.
     */
    // Fixes the kind (rule): Buttons under the camera at the top when the status bar ends above it
    @Test fun noScreenKeepsClearOfTheStatusBarAlone() {
        val alone = places(Regex("""statusBarsPadding\(|WindowInsets\.statusBars\b"""))
        assertTrue("Keep clear of safeDrawing, which has the camera: $alone", alone.isEmpty())
    }

    @Test fun theWindowOfTheFullPlayerClearsTheBarToo() {
        assertTrue(
            "The full player opens its own window",
            File(ui, "ui/GalleryPlayer.kt").readText().let {
                SourceText.holds(it, "Dialog(onDismissRequest = onClose") &&
                    it.contains("ClearNavigationBar()")
            }
        )
    }

    @Test fun theActivityAndThePreviewMakeTheNavigationBarTransparentAndTurnTheVeilOff() {
        for (path in listOf("MainActivity.kt", "preview/ThemePreviewActivity.kt")) {
            val file = if (path.startsWith("preview")) {
                File("src/debug/kotlin/io/github/yyan115/opentune/$path")
            } else {
                File(ui, path)
            }
            val text = file.readText()
            assertTrue(
                "$path asks for a transparent navigation bar",
                text.contains("enableEdgeToEdge(") && SourceText.holds(
                    text,
                    "navigationBarStyle = SystemBarStyle.auto(" +
                        "android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)"
                )
            )
            assertTrue(
                "$path turns the contrast veil off",
                SourceText.holds(text, "isNavigationBarContrastEnforced = false")
            )
        }
    }

    /** The places of the code, without its comments and spaces, that [pattern] finds. */
    private fun places(pattern: Regex) = screens.flatMap { file ->
        pattern.findAll(SourceText.squeeze(SourceText.code(file.readText()))).map {
            "${file.name}: ${it.value}"
        }.toList()
    }

    /**
     * With the phone on its side, the buttons and the camera are at the left or at the right, by
     * the way it is turned. A screen that keeps clear of one side has its controls under them the
     * other way.
     */
    // Fixes: Buttons under the system buttons and cut navigation labels with the phone on its side
    // Fixes the kind (rule): Buttons under the system buttons and cut navigation labels with the phone on its side
    @Test fun noScreenKeepsClearOfOneSideOnly() {
        val wrong = places(Regex("""WindowInsetsSides\.(Start|End|Left|Right)\b"""))
        assertTrue("Keep clear of both sides, with Horizontal: $wrong", wrong.isEmpty())
    }

    /** An element that is as wide as its content needs loses a part of it to the padding. */
    // Fixes: Buttons under the system buttons and cut navigation labels with the phone on its side
    @Test fun noElementOfAFixedWidthTakesTheSidesFromItsOwnWidth() {
        val arguments = """[^()]*+(?:\([^()]*+(?:\([^()]*+\)[^()]*+)*+\)[^()]*+)*+"""
        val pattern = Regex(
            """\.(?:requiredWidth|width|size)\([\d.]+\.dp\)(?:\.\w+\($arguments\))*?""" +
                """\.(?:\w+(?:Drawing|Content|Bars|Cutout)Padding\(\)|""" +
                """windowInsetsPadding\(WindowInsets\.\w+\))"""
        )
        val rail = "Modifier.width(84.dp).fillMaxHeight().safeDrawingPadding()"
        assertTrue("The rule finds an element that breaks it", pattern.containsMatchIn(rail))
        val wrong = places(pattern)
        assertTrue("Keep clear of the sides outside the element: $wrong", wrong.isEmpty())
    }

    @Test fun theWindowBehindTheAppHasTheColourOfTheTheme() {
        val text = File(ui, "MainActivity.kt").readText()
        assertEquals(
            "The activity paints its window with the background of the theme",
            true,
            text.contains("setBackgroundDrawable")
        )
    }
}
