package io.github.yyan115.opentune.threads

import kotlin.reflect.KClass
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings

/**
 * Model checking with Lincheck, for a class without Android. Lincheck makes random scenarios of the
 * operations of a structure, runs the threads of each scenario one step at a time, and switches
 * between them at the reads, the writes and the locks. It tries many orders of the steps, so a lock
 * that is missing is found on every computer and in every run. The results must be those of some
 * order of the operations on the specification.
 */
object ModelChecks {
    /**
     * Checks a [structure] with [before] operations before the two threads start. A structure that
     * is used once needs none, because an operation before the threads can settle its state.
     */
    fun check(structure: KClass<*>, specification: KClass<*>, before: Int = 1) =
        Lincheck.runConcurrentTest(
            LincheckSettings {
                modelChecking()
                scenarioGeneration {
                    sequentialSpecification = specification.java
                    randomScenarios = ThreadHistories.count(SCENARIOS)
                    invocationsPerScenario =
                        ThreadHistories.number("LINCHECK_INVOCATIONS", INVOCATIONS)
                    threads = 2
                    operationsPerThread = OPERATIONS
                    operationsBefore = before
                    operationsAfter = 1
                }
            },
            structure
        )

    private const val SCENARIOS = 30
    private const val INVOCATIONS = 1_000
    private const val OPERATIONS = 3
}
