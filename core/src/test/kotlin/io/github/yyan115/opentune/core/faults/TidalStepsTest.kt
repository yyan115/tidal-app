package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.TidalSteps
import org.junit.Assert.assertEquals
import org.junit.Test

/** The rows of the table of faults are right: each works without a fault and is sent once. */
class TidalStepsTest {
    @Test fun everyRowWorksWithoutAFaultAndSendsItsRequest() {
        assertEquals(emptyList<String>(), NetworkFaults.problemsWithoutFault(TidalSteps.all))
    }

    @Test fun everyRowHasItsOwnName() {
        assertEquals(TidalSteps.all.size, TidalSteps.all.map { it.name }.toSet().size)
    }

    @Test fun everyFaultIsTriedOnEveryRow() {
        val leftOut = TidalSteps.all.associate { it.name to NetworkFault.entries - it.covers }
        assertEquals(emptyMap<String, List<NetworkFault>>(), leftOut.filterValues { it.any() })
    }
}
