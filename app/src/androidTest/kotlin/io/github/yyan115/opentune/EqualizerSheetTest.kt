package io.github.yyan115.opentune

import android.graphics.Rect
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.playback.EqualizerInfo
import io.github.yyan115.opentune.ui.EqualizerSheet
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The list of presets shows four entries and part of the fifth, so that the listener sees that the
 * list scrolls. This holds on a small and on a large screen and at every size of the text, because
 * the height of the list follows the height of an entry.
 */
@RunWith(AndroidJUnit4::class)
class EqualizerSheetTest {
    private companion object {
        /** The space that Material keeps above the first entry of a menu and below the last. */
        const val MENU_SPACE_DP = 8

        /** The distance that Material keeps between a menu and the edge of the screen. */
        const val MENU_MARGIN_DP = 48
    }

    @get:Rule val compose = createComposeRule()

    /**
     * The height that the screen leaves for the menu, above or below the [field]. It is told from
     * the screen and not from the menu, because a menu that is too low by mistake would look like
     * a screen without room.
     */
    private fun roomFor(field: SemanticsNode, view: View, density: Float): Float {
        val screen = Rect().also(view::getWindowVisibleDisplayFrame)
        val top = field.positionOnScreen.y
        val below = screen.bottom - (top + field.size.height)
        return maxOf(top - screen.top, below) - MENU_MARGIN_DP * density
    }

    private fun check(density: Float, fontScale: Float) {
        val info = EqualizerInfo.read(InstrumentationRegistry.getInstrumentation().targetContext) {}
        assumeTrue(
            "This device has no equalizer with enough presets",
            info != null && info.presets.size >= 6
        )
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                OpenTuneTheme("dark") {
                    EqualizerSheet(Settings(equalizer = true, equalizerUsesCustom = true), {}, {})
                }
            }
        }
        val field = compose.onNode(hasText("Custom") and hasClickAction())
        val room = roomFor(field.fetchSemanticsNode(), view, density)
        field.performClick()
        compose.waitForIdle()
        // The first entry is "Flat", and the presets of the device follow it. The text of an entry
        // is in the middle of its row, so an entry that is cut off by a few pixels shows no text at
        // all. The fifth entry has to show a good part of its text, and not all of it. The texts of
        // the entries in the menu, top to bottom. The bounds of a text that is clipped are the part
        // that shows, and are empty when nothing shows.
        val menu = compose.onNode(isPopup(), useUnmergedTree = true).fetchSemanticsNode()
        fun texts(node: SemanticsNode): List<SemanticsNode> =
            (if (node.config.contains(SemanticsProperties.Text)) listOf(node) else emptyList()) +
                node.children.flatMap(::texts)
        val boxes = texts(menu).map { it.boundsInRoot }
        // A screen with less room cuts the menu, which says nothing about the height of the list.
        // One entry more is asked for, because Material keeps a distance of its own to the bars.
        val needed = (boxes[1].top - boxes[0].top) * 5.5f + 2 * MENU_SPACE_DP * density
        assumeTrue("The menu needs $needed pixels and the screen leaves $room", room >= needed)
        val full = boxes.first().height
        val shown = boxes.map { it.height / full }
        val whole = shown.takeWhile { it >= 0.999f }.size
        val part = shown.getOrNull(whole) ?: 0f
        assertTrue("Four entries show whole, and $whole do ($shown)", whole >= 4)
        assertTrue(
            "The next entry shows in part, and shows $part of its text ($shown)",
            part in 0.15f..0.85f
        )
    }

    /**
     * The labels of the bands show whole in one line, and the sliders start and end at the same
     * place in every row.
     */
    private fun checkLabels(density: Float, fontScale: Float) {
        assumeTrue(
            "This device has no equalizer",
            EqualizerInfo.read(InstrumentationRegistry.getInstrumentation().targetContext) {} !=
                null
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                OpenTuneTheme("dark") { EqualizerSheet(Settings(equalizer = true), {}, {}) }
            }
        }
        compose.waitForIdle()
        val label = Regex("""\d+ ?k?Hz|[+-]?\d+\.\d dB""")
        val labels = compose.onAllNodes(
            SemanticsMatcher("is a band label") { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { label.matches(it.text) } ==
                    true
            },
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertTrue("The band labels are on the screen", labels.size >= 6)
        labels.forEach { node ->
            val layout = ArrayList<TextLayoutResult>().also {
                val _ = node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
            }.first()
            assertTrue(
                "\"${node.config[SemanticsProperties.Text].joinToString()}\" is on one line and not cut off",
                layout.lineCount == 1 && !layout.didOverflowWidth
            )
        }
        val sliders = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        // A low screen cuts the lowest slider, and its place is that of the whole one.
        assertTrue(
            "The sliders start at the same place",
            sliders.map { it.positionInRoot.x }.distinct().size == 1 &&
                sliders.map { it.size.width }.distinct().size == 1
        )
    }

    private fun equalizer(): EqualizerInfo {
        val info = EqualizerInfo.read(InstrumentationRegistry.getInstrumentation().targetContext) {}
        assumeTrue("This device has no equalizer", info != null)
        return info!!
    }

    /** The slider of each band, from the top. */
    private fun sliders() = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
        useUnmergedTree = true
    )

    private fun levelsShown(): List<Float> = sliders().fetchSemanticsNodes().map {
        it.config[SemanticsProperties.ProgressBarRangeInfo].current
    }

    /** A preset or a restored setting changes the levels while the sheet is open. */
    @Test fun theSlidersFollowLevelsThatComeFromOutside() {
        val info = equalizer()
        var levels by mutableStateOf(List(info.bands) { 0 })
        compose.setContent {
            OpenTuneTheme("dark") {
                EqualizerSheet(Settings(equalizer = true, equalizerLevels = levels), {}, {})
            }
        }
        compose.waitForIdle()
        assertEquals("At first", levels.map(Int::toFloat), levelsShown())
        levels = List(info.bands) { if (it % 2 == 0) info.maxLevel else info.minLevel }
        compose.waitForIdle()
        assertEquals("After the change", levels.map(Int::toFloat), levelsShown())
    }

    @Test fun aDragOnABandSetsItsLevelAndTheSliderStaysThere() {
        val info = equalizer()
        var settings by mutableStateOf(Settings(equalizer = true))
        compose.setContent {
            OpenTuneTheme("dark") { EqualizerSheet(settings, { settings = it }, {}) }
        }
        compose.waitForIdle()
        // What a screen reader gets as the bounds is wider than the part that takes a finger, so
        // the finger starts and ends well inside.
        sliders()[0].performScrollTo().performTouchInput {
            swipeRight(startX = width * 0.25f, endX = width * 0.75f)
        }
        compose.waitForIdle()
        val set = settings.equalizerLevels.firstOrNull() ?: 0
        assertTrue("The drag raised the first band: $set", set in 1..info.maxLevel)
        assertEquals("The first slider", set.toFloat(), levelsShown().first(), 0f)
    }

    @Test fun labelsFitOnASmallScreen() = checkLabels(1.5f, 1f)

    @Test fun labelsFitWithTheLargestText() = checkLabels(2.6f, 2f)

    @Test fun labelsFitWithTheLargestTextOnASmallScreen() = checkLabels(1.5f, 2f)

    /**
     * The menu opens below the field in its first frames and stays there. It does not open above
     * the field and then move.
     */
    @Test fun theMenuOpensBelowTheFieldAtOnceTheFirstTime() {
        assumeTrue(
            "This device has no equalizer with enough presets",
            EqualizerInfo.read(InstrumentationRegistry.getInstrumentation().targetContext) {}.let {
                it !=
                    null &&
                    it.presets.size >= 6
            }
        )
        compose.setContent {
            OpenTuneTheme("dark") {
                EqualizerSheet(Settings(equalizer = true, equalizerUsesCustom = true), {}, {})
            }
        }
        compose.waitForIdle()
        val field = compose.onNode(
            hasText("Custom") and hasClickAction()
        ).fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onNode(hasText("Custom") and hasClickAction()).performClick()
        val tops = mutableListOf<Float>()
        repeat(6) {
            compose.mainClock.advanceTimeByFrame()
            runCatching {
                compose.onNode(
                    isPopup(),
                    useUnmergedTree = true
                ).fetchSemanticsNode().positionOnScreen.y
            }.getOrNull()?.let(tops::add)
        }
        compose.mainClock.autoAdvance = true
        assertTrue("The menu was on the screen in the first frames", tops.isNotEmpty())
        assertTrue(
            "The menu is below the field from its first frame: the field ends at ${field.bottom} and the menu starts at $tops",
            tops.all { it >= field.bottom - 8f }
        )
    }

    @Test fun onASmallScreen() = check(1.5f, 1f)

    @Test fun onANormalScreen() = check(2.6f, 1f)

    @Test fun onALargeScreen() = check(3.5f, 1f)

    @Test fun withSmallText() = check(2.6f, 0.85f)

    @Test fun withLargeText() = check(2.6f, 1.5f)

    @Test fun withTheLargestText() = check(2.6f, 2f)
}
