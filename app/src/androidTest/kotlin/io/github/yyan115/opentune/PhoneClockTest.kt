package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The time in which the phone stood still, as the steps of the clock see it. */
@RunWith(AndroidJUnit4::class)
class PhoneClockTest {
    private var time = 0L
    private var took = 0L
    private val clock = PhoneClock(sleep = { time += took }, time = { time })

    private fun stepOf(millis: Long) {
        took = millis
        clock.step()
    }

    @Test fun aStopIsWhatAStepTookBeyondTheStepOfAPhoneThatRuns() {
        stepOf(50)
        stepOf(250)
        assertEquals("A phone that runs", 0, clock.stoodStill())
        stepOf(6_000)
        assertEquals(5_750, clock.stoodStill())
        assertEquals(3, clock.counts())
        assertEquals(6_300, clock.now())
    }
}
