package io.github.yyan115.opentune

import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The device tests begin when the app can use the network, and not before. */
class AppNetworkTest {
    private var time = 0L

    /** The network of an app that Android lets use it after [ms]. */
    private fun allowedAfter(ms: Long) = AppNetwork(
        limitMs = 60_000,
        now = { time },
        pause = { time += it },
        ask = { if (time < ms) throw UnknownHostException("localhost") }
    )

    @Test fun anAppWithANetworkIsNotHeldUp() {
        assertEquals(0L, allowedAfter(0).await())
    }

    @Test fun theTestsWaitUntilAndroidLetsTheAppUseTheNetwork() {
        assertEquals(3_200L, allowedAfter(3_200).await())
    }

    @Test fun aNetworkThatStaysAwayEndsTheRunWithItsReason() {
        val failure = assertThrows(IllegalStateException::class.java) {
            val _ = allowedAfter(Long.MAX_VALUE).await()
        }
        assertEquals(
            "Android has not let the app use the network within 60000 ms: " +
                "java.net.UnknownHostException: localhost",
            failure.message
        )
        assertEquals(60_000L, time)
    }
}
