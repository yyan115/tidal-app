package io.github.yyan115.opentune.core

/**
 * The speed of the machine that runs the tests, for a limit on the time of a piece of work. A limit
 * in milliseconds fails on a runner that is a few times slower than the others, with no change of
 * the code. So the work is compared with a plain loop over the same text on the same machine.
 */
object MachineSpeed {
    @Volatile private var result = 0

    /**
     * The nanoseconds of the fastest of several runs. The others also hold what else the machine
     * did.
     */
    fun fastest(work: () -> Unit): Long = (1..8).minOf {
        val before = System.nanoTime()
        work()
        System.nanoTime() - before
    }

    /**
     * How many times as long as a plain loop over [text] the [work] takes. Both are measured in
     * turns, so that a machine that gets slower in the middle slows both.
     */
    fun timesOfALoop(text: String, work: () -> Unit): Double {
        val loop = {
            var sum = 0
            for (sign in text) sum = sum * 31 + sign.code
            result = sum
        }
        val rounds = List(5) { fastest(loop) to fastest(work) }
        return rounds.minOf { it.second }.toDouble() / rounds.minOf { it.first }
    }
}
