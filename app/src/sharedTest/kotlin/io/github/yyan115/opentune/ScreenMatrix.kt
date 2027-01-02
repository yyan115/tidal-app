package io.github.yyan115.opentune

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.appThemes

/**
 * The settings of the phone that the screen tests show every screen on, and how they report what
 * they find. The device tests and the picture tests of the build machine both take their rows,
 * their frame and their report from here, so that the two kinds of test run the same matrix.
 */
@UnstableApi
object ScreenMatrix {
    class Size(val name: String, val width: Int, val height: Int)

    /** One phone: the theme, the size of the text, the size of the screen and the direction. */
    class Row(val theme: String, val scale: Float, val size: Size, val direction: LayoutDirection)

    private val kinds = listOf(
        "overlap",
        "outside the screen",
        "a control with no name",
        "controls on top of each other",
        "touch area under 48 dp",
        "cut by the edge",
        "has contrast"
    )

    val sizes = listOf(Size("small", 320, 568), Size("normal", 393, 852), Size("wide", 600, 960))

    /** The same screens on their side, as a listener holds a phone or a tablet in two hands. */
    val turnedSizes = sizes.map { Size("turned ${it.name}", it.height, it.width) }

    /**
     * The rows of the covering array of the settings, in which every [strength] of them meet. The
     * screens stand upright, or lie on their side when they are [turned].
     */
    fun rows(strength: Int = 2, turned: Boolean = false): List<Row> = CoveringArray.generate(
        listOf(
            appThemes.map { it.id },
            listOf(1.0f, 1.3f, 2.0f),
            if (turned) turnedSizes else sizes,
            listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)
        ),
        strength
    ).map { Row(it[0] as String, it[1] as Float, it[2] as Size, it[3] as LayoutDirection) }

    /** What the report says of the screen that [case] shows on [row]. */
    fun where(case: ScreenCase, row: Row) =
        "${case.screen} (${case.state}) in ${row.theme}, text ${row.scale}x, " +
            "${row.size.name} screen, " +
            if (row.direction == LayoutDirection.Rtl) "right to left" else "left to right"

    /**
     * The screen as it is on a phone with the settings of [row]. The app paints its background
     * itself, so the screen is shown on it.
     */
    @Composable
    fun Frame(case: ScreenCase, row: Row, model: MainViewModel) {
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, row.scale),
            LocalLayoutDirection provides row.direction
        ) {
            OpenTuneTheme(row.theme) {
                Surface(
                    Modifier.size(row.size.width.dp, row.size.height.dp).testTag("matrix-screen"),
                    color = MaterialTheme.colorScheme.background
                ) { case.content(model) }
            }
        }
    }

    private fun kind(line: String) = line.substringAfter(": ").let { rest ->
        kinds.firstOrNull { rest.contains(it) } ?: rest.take(30)
    }

    /**
     * The message of a failure. It groups the problems by screen and by rule, with the first
     * example of each, so that a long list can be read.
     */
    fun report(renders: Int, failures: List<String>): String {
        val groups = failures.distinct().groupBy { it.substringBefore(" (") + " / " + kind(it) }
        return "$renders renders, ${failures.size} problems in ${groups.size} groups:\n" +
            groups.entries.sortedByDescending { it.value.size }.joinToString("\n") {
                "${it.value.size} x ${it.key}, for example: ${it.value.first().take(260)}"
            }
    }
}
