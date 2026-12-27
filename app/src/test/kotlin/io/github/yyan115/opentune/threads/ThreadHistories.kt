package io.github.yyan115.opentune.threads

import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings

/**
 * One call in a scenario: [name] for the report, [real] on the object under test and [spec] on the
 * specification, which is a plain object that holds what the object must hold.
 */
class Call<R, S>(val name: String, val real: (R) -> Any?, val spec: (S) -> Any?)

/**
 * Checks an object that two threads call at the same time, with Lincheck stress testing the threads
 * of a scenario. Each thread makes its calls in order, and the results must be those of some order
 * of all the calls on the specification, in which the calls of a thread keep their order. Calls
 * before the threads start and after they end come first and last. That holds for every object
 * that is correct, and no order explains a result that shows a lost or a torn write.
 *
 * The lambda form of Lincheck is used because it runs the threads of the scenario inside the
 * block, so the object under test may start threads of its own, and the test may run under
 * Robolectric, which loads the classes of the app in a class loader of its own.
 */
object ThreadHistories {
    fun number(name: String, default: Int) = System.getenv(name)?.toIntOrNull() ?: default

    /** One scenario: calls before, the calls of each thread, and calls after. */
    class Scenario<R, S>(
        val before: List<Call<R, S>>,
        val threads: List<List<Call<R, S>>>,
        val after: List<Call<R, S>>
    ) {
        override fun toString() = "before " + before.map { it.name } + ", " +
            threads.mapIndexed { index, calls -> "thread $index " + calls.map { it.name } } +
            ", after " + after.map { it.name }
    }

    /**
     * Random scenarios of [calls], two threads with [length] calls, from a seed that is the same in
     * every run, or the seed of LINCHECK_SEED.
     */
    fun <R, S> scenarios(
        calls: List<Call<R, S>>,
        count: Int,
        length: Int = 3,
        seed: Long = System.getenv("LINCHECK_SEED")?.toLongOrNull() ?: 1L
    ): List<Scenario<R, S>> {
        val random = Random(seed)
        return List(count) {
            Scenario(
                listOf(calls.random(random)),
                List(2) { List(length) { calls.random(random) } },
                listOf(calls.random(random))
            )
        }
    }

    /**
     * Whether some order of the calls of [seen] gives, on a new specification, the results that the
     * threads saw. [seen] holds the calls before, those of each thread and those after.
     */
    private fun <R, S> explained(
        before: List<Pair<Call<R, S>, Any?>>,
        threads: List<List<Pair<Call<R, S>, Any?>>>,
        after: List<Pair<Call<R, S>, Any?>>,
        specification: () -> S
    ): Boolean {
        fun matches(order: List<Pair<Call<R, S>, Any?>>): Boolean {
            val spec = specification()
            return order.all { (call, result) -> call.spec(spec) == result }
        }

        fun orders(position: List<Int>, order: List<Pair<Call<R, S>, Any?>>): Boolean {
            if (position.indices.all { position[it] == threads[it].size }) {
                return matches(order + after)
            }
            return position.indices.any { thread ->
                position[thread] < threads[thread].size &&
                    orders(
                        position.mapIndexed { index, at -> if (index == thread) at + 1 else at },
                        order + threads[thread][position[thread]]
                    )
            }
        }
        return orders(List(threads.size) { 0 }, before)
    }

    /**
     * Runs [scenario] on a new object of [create], [invocations] times under the scheduler of the
     * system, and fails with the results of the threads when no order explains them. [close] ends
     * the object.
     */
    fun <R, S> check(
        scenario: Scenario<R, S>,
        invocations: Int,
        create: () -> R,
        specification: () -> S,
        close: (R) -> Unit = {}
    ) = check(listOf(scenario), invocations, create, specification, close)

    /**
     * Runs the [scenarios] one after the other, [invocations] times each, in one run of Lincheck,
     * which takes a few seconds to start when many classes are loaded. The scenarios of a stress
     * test need no order, so the block takes the next one at every run.
     */
    fun <R, S> check(
        scenarios: List<Scenario<R, S>>,
        invocations: Int,
        create: () -> R,
        specification: () -> S,
        close: (R) -> Unit = {}
    ) {
        val next = AtomicInteger()
        val settings = LincheckSettings {
            invocationTimeoutMs = TIMEOUT_MS
            stress()
        }
        val runs = number("LINCHECK_INVOCATIONS", invocations) * scenarios.size
        Lincheck.runConcurrentTest(runs, settings) {
            val scenario = scenarios[next.getAndIncrement() % scenarios.size]
            val subject = create()
            val before = scenario.before.map { it to it.real(subject) }
            val first = mutableListOf<Pair<Call<R, S>, Any?>>()
            val second = mutableListOf<Pair<Call<R, S>, Any?>>()
            val calls = scenario.threads
            val one = thread { for (call in calls[0]) first += call to call.on(subject) }
            val two = thread { for (call in calls[1]) second += call to call.on(subject) }
            one.join()
            two.join()
            val seen = listOf(first, second)
            val after = scenario.after.map { it to it.real(subject) }
            close(subject)
            check(explained(before, seen, after, specification)) {
                "No order explains the results of $scenario: before " +
                    before.map { it.first.name to it.second } + ", " +
                    seen.mapIndexed { i, calls ->
                        "thread $i " + calls.map { it.first.name to it.second }
                    } + ", after " + after.map { it.first.name to it.second }
            }
        }
    }

    /**
     * The result of a call in a thread. An exception is a result as well, one that no order
     * explains. It would end the thread otherwise, and the calls that are left would look right.
     */
    private fun <R> Call<R, *>.on(subject: R): Any? = try {
        real(subject)
    } catch (error: Exception) {
        error
    }

    /** The scenarios of a short run, or the number of LINCHECK_SCENARIOS. */
    fun count(default: Int) = number("LINCHECK_SCENARIOS", default)

    private const val TIMEOUT_MS = 60_000L
}
