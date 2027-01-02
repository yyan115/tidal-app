package io.github.yyan115.opentune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.AppVersion
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The order of the Settings list, the custom time of Avoid repeats and the version line. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SettingsPagesTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = 1)
    val closedKeyboard = ClosedKeyboard()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val minutes get() = model.state.value.settings.avoidRepeatMinutes

    @Before fun openSettings() {
        compose.runOnIdle {
            model.settings {
                it.copy(theme = "dark", welcomeDone = true, offline = false, avoidRepeatMinutes = 0)
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @After fun reset() {
        compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 0) } }
    }

    private fun top(text: String) =
        compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    @IgnorableReturnValue
    private fun scrollTo(text: String) =
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText(text))

    /**
     * Scrolls so that the row of [text] is at the top of the list. A lazy list does not scroll to a
     * row that is already on the screen, even when only part of it shows, and the rows below it may
     * then be off the screen. So the list moves on by the distance that is left.
     */
    private fun bringToTop(text: String) {
        scrollTo(text)
        val list = compose.onNodeWithTag("settings-list")
        val distance = compose.onNode(hasText(text)).fetchSemanticsNode().boundsInRoot.top -
            list.fetchSemanticsNode().boundsInRoot.top
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
            val _ = scroll(0f, distance)
        }
        compose.waitForIdle()
    }

    @Test fun avoidRepeatsIsAnExperimentalFeatureAndNoSectionHoldsOnlyOneRow() {
        compose.onAllNodesWithText("Playback").assertCountEquals(0)
        bringToTop("Experimental")
        compose.onNodeWithText(
            "Features that are still in development and may change or not work correctly"
        ).assertIsDisplayed()
        assertTrue(top("Experimental") < top("Avoid repeats"))
        assertTrue(top("Avoid repeats") < top("Equalizer"))
        bringToTop("Data")
        compose.onAllNodesWithText("Listening").assertCountEquals(0)
        assertTrue("Listening statistics sits in Data", top("Data") < top("Listening statistics"))
        assertTrue(top("Listening statistics") < top("Back up data"))
    }

    @Test fun everyPageThatOpensFromSettingsHasItsTitleAtTheSamePlaceAndIsNamedAfterItsRow() {
        // Listening statistics has a button on the line of its title, and the other pages have
        // none. The title sits at the same place on all of them.
        val places = linkedMapOf<String, androidx.compose.ui.geometry.Rect>()
        for (row in listOf("Theme", "Listening statistics", "Avoid repeats", "Licenses")) {
            scrollTo(row)
            compose.onNode(hasText(row) and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithTag("page-title").assertTextEquals(row)
            places[row] = compose.onNodeWithTag("page-title").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
            }
        }
        assertEquals(
            "The titles start at the same height: $places",
            1,
            places.values.map { it.top }.toSet().size
        )
        assertEquals(
            "The titles are as tall as each other: $places",
            1,
            places.values.map { it.height }.toSet().size
        )
        assertEquals(
            "The titles start at the same distance from the edge: $places",
            1,
            places.values.map { it.left }.toSet().size
        )
    }

    @Test fun theVersionLineSaysPrereleaseUntilTheFirstFullRelease() {
        scrollTo("Licenses")
        val shown = if (AppVersion.isPrerelease(BuildConfig.VERSION_NAME)) {
            "${BuildConfig.VERSION_NAME} (prerelease)"
        } else {
            BuildConfig.VERSION_NAME
        }
        scrollTo(shown)
        compose.onNodeWithText(shown).assertIsDisplayed()
    }

    /** Presses an option of Avoid repeats, which can be below the edge of a low screen. */
    private fun pressOption(name: String) {
        compose.onNodeWithTag("repeats-list").performScrollToNode(hasText(name))
        compose.onNodeWithText(name).performScrollTo().performClick()
    }

    private fun openAvoidRepeats() {
        scrollTo("Avoid repeats")
        compose.onNode(hasText("Avoid repeats") and hasClickAction()).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("repeats-list").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun field(tag: String) = compose.onNodeWithTag(tag)

    @Test fun aCustomTimeIsEnteredAsDaysHoursAndMinutesAndOnlyAValidTimeApplies() {
        openAvoidRepeats()
        pressOption("Custom")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 2 * 24 * 60 }
        // The fields are on the screen at once, also on a small one where they start below the
        // options.
        listOf("repeats-days", "repeats-hours", "repeats-minutes").forEach {
            field(it).assertIsDisplayed()
        }
        field("repeats-days").assertTextContains("2")
        field("repeats-hours").assertTextContains("0")
        field("repeats-minutes").assertTextContains("0")
        field("repeats-hours").performTextReplacement("6")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == (2 * 24 + 6) * 60 }
        field("repeats-minutes").performTextReplacement("90")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == (2 * 24 + 6) * 60 + 90 }
        // The fields go to zero one after the other. The last step would give a window of zero, so
        // the window stays at the step before it.
        field("repeats-minutes").performTextReplacement("0")
        field("repeats-hours").performTextReplacement("0")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 2 * 24 * 60 }
        field("repeats-days").performTextReplacement("0")
        compose.waitForIdle()
        assertEquals("A time of zero leaves the window as it was", 2 * 24 * 60, minutes)
        field("repeats-days").performTextReplacement("366")
        compose.waitForIdle()
        assertEquals("More than 365 days leaves the window as it was", 2 * 24 * 60, minutes)
        field("repeats-days").performTextReplacement("365")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 365 * 24 * 60 }
        field("repeats-hours").performTextReplacement("1")
        compose.waitForIdle()
        assertEquals(
            "One hour more than 365 days leaves the window as it was",
            365 * 24 * 60,
            minutes
        )
        field("repeats-days").performTextReplacement("0")
        field("repeats-hours").performTextReplacement("0")
        field("repeats-minutes").performTextReplacement("5")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 5 }
    }

    /**
     * Waits until [text] shows. A field opens the keyboard, and the page moves above it over a few
     * frames.
     */
    private fun waitShown(text: String) = compose.waitUntilWhileThePhoneRuns(5_000) {
        runCatching { compose.onNodeWithText(text).assertIsDisplayed() }.isSuccess
    }

    // Fixes: Message under the custom time of Avoid repeats hidden by the keyboard on a small screen
    @Test fun theRangeIsNeverShownAndEachWrongTimeSaysWhy() {
        openAvoidRepeats()
        pressOption("Custom")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 2 * 24 * 60 }
        compose.onAllNodesWithText("1 minute to 365 days").assertCountEquals(0)
        listOf(
            "Time must not be empty",
            "Time must be at least 1 minute",
            "Time must be 365 days or less"
        ).forEach { compose.onAllNodesWithText(it).assertCountEquals(0) }
        field("repeats-days").performTextReplacement("")
        field("repeats-hours").performTextReplacement("")
        field("repeats-minutes").performTextReplacement("")
        waitShown("Time must not be empty")
        field("repeats-days").performTextReplacement("0")
        waitShown("Time must be at least 1 minute")
        field("repeats-days").performTextReplacement("366")
        waitShown("Time must be 365 days or less")
        field("repeats-days").performTextReplacement("3")
        listOf(
            "Time must not be empty",
            "Time must be at least 1 minute",
            "Time must be 365 days or less"
        ).forEach { compose.onAllNodesWithText(it).assertCountEquals(0) }
    }

    @Test fun aTimeInMinutesAlone() {
        openAvoidRepeats()
        pressOption("Custom")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 2 * 24 * 60 }
        field("repeats-days").performTextReplacement("0")
        field("repeats-minutes").performTextReplacement("45")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 45 }
    }

    @Test fun aCustomTimeOpensAsCustomAndAPresetOpensAsItself() {
        compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 2160) } }
        openAvoidRepeats()
        compose.onNodeWithTag("repeats-list").performScrollToNode(hasTestTag("repeats-minutes"))
        field("repeats-days").assertTextContains("1")
        field("repeats-hours").assertTextContains("12")
        field("repeats-minutes").assertTextContains("0")
        pressOption("1 day")
        compose.waitUntilWhileThePhoneRuns(5_000) { minutes == 24 * 60 }
        compose.onAllNodesWithTag("repeats-days").assertCountEquals(0)
    }
}
