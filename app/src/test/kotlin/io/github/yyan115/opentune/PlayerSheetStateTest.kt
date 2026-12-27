package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import io.github.yyan115.opentune.ui.FollowPlayerState
import io.github.yyan115.opentune.ui.PlayerSheet
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The full player is where the app says that it is, whatever moved it. A player that is on the
 * screen while the app holds it for closed cannot be closed.
 */
@RunWith(RobolectricTestRunner::class)
class PlayerSheetStateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var open by mutableStateOf(false)
    private lateinit var sheet: PlayerSheet

    /** What happens to the player between two frames, when the app said [before] that it was. */
    private val moves = mapOf<String, () -> Unit>(
        "opened at once and closed" to {
            sheet.openAtOnce()
            open = true
            open = false
        },
        "opened at once, but never said to be open" to { sheet.openAtOnce() },
        "moved open and closed" to {
            sheet.moveTo(true)
            open = true
            open = false
        }
    )

    @Test fun thePlayerIsWhereTheAppSaysAfterWhateverMovedIt() {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val made = remember { PlayerSheet(open, scope) }
            sheet = made
            FollowPlayerState(made, open)
        }
        for ((name, move) in moves) {
            compose.runOnIdle { move() }
            compose.waitForIdle()
            assertEquals(name, 0f, sheet.progress, 0f)
            assertEquals(name, 0f, sheet.target, 0f)
        }
    }

    @Test fun aPlayerThatTheAppSaysIsOpenStaysOpen() {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val made = remember { PlayerSheet(open, scope) }
            sheet = made
            FollowPlayerState(made, open)
        }
        compose.runOnIdle {
            sheet.openAtOnce()
            open = true
        }
        compose.waitForIdle()
        assertEquals(1f, sheet.progress, 0f)
    }
}
