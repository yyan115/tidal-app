package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The wait for a screen that rests, which a stop of the phone does not end. */
@RunWith(AndroidJUnit4::class)
class QuietScreenTest {
    private var waits = 0

    /** The wait of Android, which gives up the first [times]. */
    private fun givesUp(times: Int): (Long, Long) -> Unit = { _, _ ->
        if (++waits <= times) throw TimeoutException()
    }

    @Test fun aScreenThatRestsIsAskedOnce() {
        assertTrue(QuietScreen.settle(wait = givesUp(0)))
        assertEquals(1, waits)
    }

    @Test fun aStopInTheFirstWaitIsNoMovement() {
        assertTrue(QuietScreen.settle(wait = givesUp(1)))
        assertEquals(2, waits)
    }

    @Test fun aScreenThatNeverRestsIsSaidToMove() {
        assertFalse(QuietScreen.settle(wait = givesUp(9)))
        assertEquals(2, waits)
    }

    @Test fun theScreenOfThePhoneComesToRest() = assertTrue(QuietScreen.settle())
}
