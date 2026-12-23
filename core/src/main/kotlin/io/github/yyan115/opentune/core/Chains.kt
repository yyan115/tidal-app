package io.github.yyan115.opentune.core

/**
 * The most steps of a chain that something else has made, such as the causes of an error. A real
 * chain has a few steps. One that comes back to its start has no end, and a loop over it would keep
 * the app busy until the memory is full.
 */
const val MAX_CHAIN = 100

/**
 * [first] and everything that [next] leads to from there, one after the other, and never more than
 * [limit] of them. Every loop that follows a chain goes through this function, because the length
 * of a chain is decided by its data and not by the code that follows it.
 */
fun <T : Any> chain(first: T?, limit: Int = MAX_CHAIN, next: (T) -> T?): List<T> =
    generateSequence(first, next).take(limit).toList()

/**
 * This error and what caused it, from the outside to the inside. Java lets two errors name each
 * other as their cause.
 */
val Throwable.causes: List<Throwable> get() = chain(this) { it.cause }
