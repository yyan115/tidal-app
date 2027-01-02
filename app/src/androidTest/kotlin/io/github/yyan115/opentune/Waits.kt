package io.github.yyan115.opentune

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue

/** The limit of Compose counts every stop of the phone, so it lies far beyond the one of a wait. */
private const val LIMIT_OF_COMPOSE_MS = 600_000L

/**
 * Waits as waitUntil of Compose does, with a limit that counts only while the phone runs, see
 * [PhoneClock]. Compose compares the clock right after a look, so a stop of the emulator ended a
 * wait whose state had come long before. The state is looked at once more after the limit.
 */
fun ComposeTestRule.waitUntilWhileThePhoneRuns(
    timeoutMillis: Long = 5_000,
    clock: PhoneClock = PhoneClock.phone,
    condition: () -> Boolean
) {
    val limit = RunningLimit(timeoutMillis, clock)
    var met = false
    waitUntil(LIMIT_OF_COMPOSE_MS) {
        met = condition()
        met || limit.isOver()
    }
    assertTrue("The state did not come in $timeoutMillis ms in which the phone ran", met)
}

private class RunningLimit(private val millis: Long, private val clock: PhoneClock) {
    private val start = clock.now()
    private val stoodBefore = clock.stoodStill()
    private var passedAtCount: Long? = null

    /**
     * Whether the phone ran for longer than the limit. The clock can count a stop a moment after
     * it ended, so the limit is over only once the clock has looked twice more.
     */
    fun isOver(): Boolean {
        if (clock.now() - start - (clock.stoodStill() - stoodBefore) <= millis) {
            passedAtCount = null
            return false
        }
        val first = passedAtCount ?: clock.counts().also { passedAtCount = it }
        return clock.counts() >= first + 2
    }
}

/**
 * A pop-up or a sheet has a window of its own, which a slow phone lays out a moment after the
 * control that opens it was pressed. Its nodes can exist before they are displayed, so a test that
 * checks or presses them waits for this first.
 */
fun ComposeTestRule.waitUntilDisplayed(matcher: SemanticsMatcher, timeoutMillis: Long = 10_000) {
    waitUntil(timeoutMillis) { runCatching { onNode(matcher).assertIsDisplayed() }.isSuccess }
}

/**
 * Scrolls [list] to [row]. A page reads its songs beside the main thread and shows the spinner
 * meanwhile, which Compose does not count as work, and a scroll goes through a list once. So the
 * list goes to the row or to the spinner, whichever it has, until it has the row. A list that has
 * loaded without the row has neither, and the scroll fails.
 */
fun ComposeTestRule.scrollToRow(
    list: SemanticsNodeInteraction,
    row: SemanticsMatcher,
    timeoutMillis: Long = 15_000
) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val spinner = hasContentDescription(context.getString(R.string.loading))
    // A lazy list holds the rows near the place where it stands, so each look scrolls anew.
    waitUntil(timeoutMillis) {
        val _ = list.performScrollToNode(row or spinner)
        onAllNodes(row).fetchSemanticsNodes().isNotEmpty()
    }
}

/**
 * Waits until the list with the tag [list] is open and holds [row], and scrolls the row into view.
 * A lazy list knows only the rows on the screen, and a low screen shows few of them. A test whose
 * list is open already takes [scrollToRow], which fails at once for a row that is not there.
 */
fun ComposeTestRule.scrollUntilThere(
    list: String,
    row: SemanticsMatcher,
    timeoutMillis: Long = 10_000
) {
    waitUntilWhileThePhoneRuns(timeoutMillis) {
        runCatching { onNodeWithTag(list).performScrollToNode(row) }.isSuccess
    }
}
