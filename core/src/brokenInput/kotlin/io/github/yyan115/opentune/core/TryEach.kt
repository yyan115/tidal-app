package io.github.yyan115.opentune.core

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Tries every case of [cases] with [tryCase] on [threads] threads, each with a stand-in of its own
 * that [standIn] makes. One thread makes the cases, so they are the same ones for every number of
 * threads. A case that fails ends the others, and its failure names the number of the cases.
 */
fun <S, C> tryEach(
    config: PropTestConfig,
    cases: Arb<C>,
    standIn: () -> S,
    threads: Int = Generated.threads,
    tryCase: suspend S.(C) -> Unit
) = runBlocking<Unit> {
    if (threads == 1) {
        val only = standIn()
        val _ = checkAll(config, cases) { only.tryCase(it) }
    } else {
        val waiting = Channel<C>(threads)
        repeat(threads) {
            val _ = launch(Dispatchers.Default) {
                val own = standIn()
                for (case in waiting) {
                    runCatching { own.tryCase(case) }.getOrElse {
                        throw AssertionError("GENERATED_SEED ${config.seed}: ${it.message}", it)
                    }
                }
            }
        }
        val _ = checkAll(config, cases) { waiting.send(it) }
        val _ = waiting.close()
    }
}
