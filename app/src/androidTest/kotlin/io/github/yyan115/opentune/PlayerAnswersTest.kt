package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The wait for the first answer of the player, before a test asks it for a song. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerAnswersTest {
    @get:Rule(order = 0)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    @Test fun thePlayerHasAnsweredAtTheReturn() {
        val screen = model
        compose.awaitThePlayer(screen)
        assertTrue(screen.state.value.playback.known)
        awaitThePlayer(screen)
    }

    @Test fun theWaitEndsWithTheAnswerAndNotBefore() {
        var looks = 0
        awaitTheAnswer(20_000) { ++looks == 3 }
        assertEquals(3, looks)
    }

    @Test fun aPlayerThatNeverAnswersFailsTheWait() {
        val failure = assertThrows(AssertionError::class.java) { awaitTheAnswer(200) { false } }
        assertEquals("The player gave no answer in 200 ms", failure.message)
    }
}
