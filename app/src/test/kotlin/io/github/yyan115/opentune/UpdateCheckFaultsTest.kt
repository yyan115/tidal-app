package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Done
import io.github.yyan115.opentune.core.Expect
import io.github.yyan115.opentune.core.FaultRow
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.Outcome
import io.github.yyan115.opentune.data.UpdateChecker
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The check for a new release under every fault of the network. The check never fails the app: it
 * gives the newer release when the answer of GitHub is whole, and it gives nothing and writes what
 * went wrong, once, in every other case.
 */
@RunWith(Parameterized::class)
class UpdateCheckFaultsTest(private val fault: NetworkFault) {
    companion object {
        private const val RELEASES =
            """[{"tag_name":"v9.9.9","html_url":"https://example.test/release","draft":false}]"""

        private val check = FaultRow(
            "GET /releases",
            "GET /releases",
            NetworkFaults.reply(RELEASES),
            base = { Expect.Anything }
        ) { wire ->
            val written = CopyOnWriteArrayList<String>()
            val checker =
                UpdateChecker(wire.http, { detail, _ ->
                    written += detail
                }, wire.server.url("/releases"))
            val outcome = NetworkFaults.attempt { runBlocking { checker.newer("0.1.0") } }
            Done(outcome, left(outcome, written, wire.fault))
        }

        private fun left(outcome: Outcome, written: List<String>, fault: NetworkFault?): String? {
            val value = (outcome as? Outcome.Returned)?.value
            return when {
                value == null -> "the check failed the app: ${(outcome as Outcome.Failed).error}"

                fault == null || fault == NetworkFault.SLOW_BODY ->
                    if (value.contains("9.9.9") &&
                        written.isEmpty()
                    ) {
                        null
                    } else {
                        "no release came: $value $written"
                    }

                value != "null" -> "a release came although the answer was damaged: $value"

                written.size != 1 -> "the failure was written ${written.size} times: $written"

                else -> null
            }
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun faults(): List<NetworkFault> = NetworkFault.entries
    }

    @Test fun theCheckEndsInTheWayTheFaultDemands() {
        assertEquals(emptyList<String>(), NetworkFaults.problems(listOf(check), fault))
    }
}
