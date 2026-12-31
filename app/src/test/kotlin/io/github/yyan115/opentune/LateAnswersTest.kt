package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What comes late, and what was left open, stays with the song or the playlist that it is
 * about.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class LateAnswersTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }
    private val model get() = stage.model

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun words(id: Int, vararg values: Any) = compose.onNodeWithText(stage.text(id, *values))

    private fun there(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun untilThere(text: String) = stage.until("\"$text\" is on the screen") { there(text) }

    private val mine = Release("mine", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9")

    /** Holds the answer about the people of each song until it is opened. */
    @Volatile private var answers = mapOf<String, CountDownLatch>()

    private fun openMine() {
        stage.playlists += "mine" to "Mine"
        stage.playlists += "other" to "Other"
        stage.songs["mine"] = CopyOnWriteArrayList(listOf(1, 2))
        stage.show()
        compose.runOnIdle { model.open(mine) }
        untilThere("Song 2")
    }

    private fun creditsOf(number: Int) {
        compose.onNodeWithContentDescription(stage.text(R.string.track_options, "Song $number"))
            .performClick()
        words(R.string.album_credits).performClick()
    }

    private fun closeSheet() {
        val sheet = SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss) and
            SemanticsMatcher.keyNotDefined(SemanticsProperties.PaneTitle)
        compose.onNode(sheet).performSemanticsAction(SemanticsActions.Dismiss)
        stage.until("the sheet is closed") { model.state.value.credits == null }
    }

    /** Waits until every answer that was on its way has been handled. */
    private fun settle() {
        stage.until("the answers") { stage.app.http.dispatcher.runningCallsCount() == 0 }
        compose.waitForIdle()
    }

    // Fixes: Credits of one song shown under another after a slow answer
    // Fixes the kind (table): Credits of one song shown under another after a slow answer
    @Test fun theCreditsOfASheetAreThoseOfItsSong() {
        val song = Regex("tracks/(\\d)/credits")
        stage.before = { line ->
            song.find(line)?.let { answers[it.groupValues[1]]?.await(20, TimeUnit.SECONDS) }
        }
        stage.instead = { line ->
            song.find(line)?.let {
                val name = "Person ${it.groupValues[1]}"
                MockResponse().setBody(
                    """{"items":[{"type":"Producer","contributors":[{"name":"$name"}]}]}"""
                )
            }
        }
        openMine()
        // The answer for the first song comes after the one for the second, and before it.
        for (order in listOf(listOf("2", "1"), listOf("1", "2"))) {
            answers = mapOf("1" to CountDownLatch(1), "2" to CountDownLatch(1))
            creditsOf(1)
            stage.until("the request") { stage.asked("tracks/1/credits") > 0 }
            closeSheet()
            creditsOf(2)
            for (id in order) {
                answers.getValue(id).countDown()
                if (id == "2") untilThere("Person 2")
                Thread.sleep(100)
                compose.waitForIdle()
                assertEquals("Answers in the order $order", false, there("Person 1"))
            }
            settle()
            assertEquals("After both answers, $order", true, there("Person 2"))
            assertEquals("After both answers, $order", false, there("Person 1"))
            closeSheet()
        }
    }
}
