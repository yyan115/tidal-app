package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** How long a tap on the player notification holds the first picture for the player. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayerWaitTest {
    @Test fun thePictureWaitsTwoSecondsAtMost() {
        assertEquals(2_000L, MainActivity.playerWaitMs)
    }
}
