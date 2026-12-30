package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.ListenSteps
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import org.junit.Assert.assertEquals
import org.junit.Test

/** The table of the requests of the ListenBrainz client runs a case for every fault. */
class ListenStepsTest {
    private val rows = ListenSteps.all + ListenSteps.uploads

    @Test fun everyRowWorksWithoutAFaultAndSendsItsRequest() {
        assertEquals(emptyList<String>(), NetworkFaults.problemsWithoutFault(rows))
    }

    @Test fun everyFaultIsTriedOnEveryRow() {
        val leftOut = rows.associate { it.name to NetworkFault.entries - it.covers }
        assertEquals(emptyMap<String, List<NetworkFault>>(), leftOut.filterValues { it.any() })
    }
}
