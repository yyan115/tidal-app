package io.github.yyan115.opentune

import android.os.SystemClock
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.ui.MainViewModel

private const val ANSWER_LIMIT_MS = 20_000L

/**
 * Waits for the first answer of the player. The screen connects to it through the system process,
 * and until the answer comes a tap on a song is dropped and nothing asks again. The answer comes
 * also after an error.
 */
@UnstableApi
fun ComposeTestRule.awaitThePlayer(model: MainViewModel) =
    waitUntil(ANSWER_LIMIT_MS) { model.state.value.playback.known }

/** The same for a test without a rule of Compose. */
@UnstableApi
fun awaitThePlayer(model: MainViewModel) =
    awaitTheAnswer(ANSWER_LIMIT_MS) { model.state.value.playback.known }

internal fun awaitTheAnswer(limitMillis: Long, known: () -> Boolean) {
    val end = SystemClock.uptimeMillis() + limitMillis
    while (!known()) {
        if (SystemClock.uptimeMillis() >= end) {
            throw AssertionError("The player gave no answer in $limitMillis ms")
        }
        SystemClock.sleep(20)
    }
}
