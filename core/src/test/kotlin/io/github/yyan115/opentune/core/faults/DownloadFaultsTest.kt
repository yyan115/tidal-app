package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.DownloadSteps
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The download of a song file under every fault, in a first try and in a try that goes on with a
 * part. A fault ends the download with an IOException, so that the app tries again. The part that
 * stays is the start of the song, and a file never counts as whole unless it is the song.
 */
@RunWith(Parameterized::class)
class DownloadFaultsTest(private val fault: NetworkFault) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun faults(): List<NetworkFault> = NetworkFault.entries
    }

    @Test fun everyTryEndsInTheWayTheFaultDemands() {
        assertEquals(emptyList<String>(), NetworkFaults.problems(DownloadSteps.all, fault))
    }
}
