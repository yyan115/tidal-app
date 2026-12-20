package io.github.yyan115.opentune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.ui.FastScroller
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The scrollbar of a long list: none on a short list, shown while the list scrolls and gone 1.5 s
 * after, a thumb that moves the list with a bubble that names where it stands, and a slider for a
 * screen reader.
 */
@RunWith(AndroidJUnit4::class)
class FastScrollTest {
    @get:Rule val compose = createComposeRule()
    private var current: LazyListState? = null
    private val state get() = current!!

    /** The state holds the views of the list, so it must not outlive the test. */
    @After fun releaseState() {
        current = null
    }

    private fun list(count: Int) {
        compose.setContent {
            OpenTuneTheme("dark") {
                val remembered = rememberLazyListState()
                current = remembered
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize().testTag("list"), remembered) {
                        items((0 until count).toList(), key = {
                            it
                        }) { Text("Row $it", Modifier.height(56.dp)) }
                    }
                    FastScroller(remembered, Modifier.align(Alignment.TopEnd)) { key ->
                        "Part ${(key as Int) / 100}"
                    }
                }
            }
        }
    }

    private fun thumbShown() = compose.onAllNodes(
        androidx.compose.ui.test.hasTestTag("fast-scroll-thumb")
    ).fetchSemanticsNodes().isNotEmpty()

    @Test fun aListShorterThanFourScreensHasNoScrollbar() {
        list(20)
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithTag("fast-scroll").assertDoesNotExist()
        assertTrue(!thumbShown())
    }

    @Test fun aLongListShowsItsScrollbarOnlyWhileItScrollsAndHidesIt1500MsAfter() {
        list(500)
        compose.waitForIdle()
        assertTrue("Nothing shows before the list scrolls", !thumbShown())
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        // The fling of the swipe ends first. The scrollbar counts from there.
        var steps = 0
        while (state.isScrollInProgress && steps++ < 300) compose.mainClock.advanceTimeBy(16)
        compose.mainClock.advanceTimeBy(1_300)
        assertTrue("The scrollbar shows until 1.5 s after the list stops", thumbShown())
        compose.mainClock.advanceTimeBy(600)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("The scrollbar is gone after 1.5 s and its fade", !thumbShown())
    }

    @Test fun theThumbMovesTheListAndItsBubbleNamesWhereTheListStands() {
        list(500)
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        compose.waitUntil(3_000) { thumbShown() }
        // The swipe moves the list further on a taller screen, so the list goes back to its top and
        // the thumb starts there on every screen.
        compose.runOnIdle { kotlinx.coroutines.runBlocking { state.scrollToItem(0) } }
        compose.waitUntil(3_000) { thumbShown() && state.firstVisibleItemIndex == 0 }
        val height = compose.onNodeWithTag("fast-scroll").fetchSemanticsNode().size.height.toFloat()
        compose.onNodeWithTag("fast-scroll-thumb").performTouchInput {
            down(center)
            moveBy(Offset(0f, height / 2))
        }
        compose.waitForIdle()
        val middle = state.firstVisibleItemIndex
        assertTrue("Half the height is near the middle of the list: $middle", middle in 180..320)
        compose.onNodeWithTag("fast-scroll-label").assertIsDisplayed()
        val label = compose.onNodeWithTag(
            "fast-scroll-label",
            useUnmergedTree = true
        ).fetchSemanticsNode()
        val texts = generateSequence(listOf(label)) { nodes ->
            nodes.flatMap { it.children }.ifEmpty { null }
        }.flatten()
            .flatMap {
                it.config.getOrElse(SemanticsProperties.Text) { emptyList() }
            }.map { it.text }.toList()
        assertEquals(
            "The bubble names the part of the first row",
            listOf("Part ${middle / 100}"),
            texts
        )
        // The name can be read: its line has room in the bubble, and the bubble lies on the screen
        // beside the thumb, not under it.
        val name = compose.onNode(hasText("Part ${middle / 100}"), useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        name.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        // The flag of an overflow of the width is set whenever the width is not limited, so the
        // width is compared with what the text needs.
        val layout = layouts.single()
        val needed = kotlin.math.ceil(layout.multiParagraph.maxIntrinsicWidth).toInt()
        assertTrue(
            "The name fits its bubble on one line: it is ${layout.size} and needs $needed px across, in ${layout.lineCount} lines",
            layout.size.width >= needed && layout.lineCount == 1 && !layout.didOverflowHeight
        )
        val bubble = compose.onNodeWithTag("fast-scroll-label").fetchSemanticsNode().boundsInRoot
        val thumb = compose.onNodeWithTag("fast-scroll-thumb").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "The bubble $bubble is beside the thumb $thumb and on the screen",
            bubble.right <= thumb.left && bubble.left >= 0f
        )
        assertTrue(
            "The name ${name.fetchSemanticsNode().boundsInRoot} lies inside its bubble $bubble",
            bubble.contains(name.fetchSemanticsNode().boundsInRoot.center)
        )
        compose.onNodeWithTag("fast-scroll-thumb").performTouchInput {
            moveBy(Offset(0f, height))
            up()
        }
        compose.waitForIdle()
        assertTrue(
            "The bottom of the thumb is the end of the list",
            state.layoutInfo.visibleItemsInfo.any { it.index == 499 }
        )
        compose.onNodeWithTag("fast-scroll-label").assertDoesNotExist()
    }

    @Test fun aScreenReaderMovesTheListThroughTheSlider() {
        list(500)
        compose.waitForIdle()
        val slider = compose.onNodeWithTag("fast-scroll").fetchSemanticsNode()
        assertEquals("Fast scroll", slider.config[SemanticsProperties.ContentDescription].single())
        compose.onNodeWithTag("fast-scroll").performSemanticsAction(SemanticsActions.SetProgress) {
            it(1f)
        }
        compose.waitForIdle()
        assertTrue(state.layoutInfo.visibleItemsInfo.any { it.index == 499 })
        compose.onNodeWithTag("fast-scroll").performSemanticsAction(SemanticsActions.SetProgress) {
            it(0f)
        }
        compose.waitForIdle()
        assertEquals(0, state.firstVisibleItemIndex)
    }
}
