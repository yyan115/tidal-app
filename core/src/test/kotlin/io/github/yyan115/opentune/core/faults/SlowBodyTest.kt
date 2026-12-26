package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.AppHttp
import io.github.yyan115.opentune.core.Cuts
import io.github.yyan115.opentune.core.DownloadSteps
import io.github.yyan115.opentune.core.ListenSteps
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.TidalSteps
import io.github.yyan115.opentune.core.Trial
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The timeout of a read counts the time without a byte, so a body that takes longer than it in
 * all, and never stops for that long, arrives whole. The run of the night tries it on every request
 * with the timeout of the app, which takes most of a minute. A run of a pull request tries it on
 * one request with a timeout of two seconds. The pauses are far shorter than the timeout in both,
 * so that a busy machine does not turn a pause into a timeout.
 */
class SlowBodyTest {
    private val rows = if (Cuts.fullSweep) {
        TidalSteps.all + ListenSteps.all + ListenSteps.uploads + DownloadSteps.all
    } else {
        TidalSteps.all.filter { it.name == "GET v1 tracks/{}" }
    }
    private val patienceMs = if (Cuts.fullSweep) {
        TimeUnit.SECONDS.toMillis(AppHttp.READ_TIMEOUT_SECONDS)
    } else {
        2_000L
    }

    @Test fun aBodyThatTakesLongerThanTheReadTimeoutInAllArrivesWhole() {
        val pauseMs = patienceMs * PAUSE_PERCENT / 100
        val trials = rows.map { row ->
            Trial(row, NetworkFault.SLOW_BODY, patienceMs = patienceMs.toInt()) { good ->
                val size = good.getBody()?.size ?: 0L
                good.throttleBody(size / (PAUSES + 1) + 1, pauseMs, TimeUnit.MILLISECONDS)
            }
        }
        assertTrue(trials.isNotEmpty())
        val started = System.nanoTime()
        assertEquals(emptyList<String>(), NetworkFaults.problems(trials))
        val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue("The bodies took $took ms, not longer than the timeout", took > patienceMs)
    }

    private companion object {
        const val PAUSES = 4
        const val PAUSE_PERCENT = 28
    }
}
