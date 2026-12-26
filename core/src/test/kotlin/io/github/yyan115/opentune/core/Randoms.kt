package io.github.yyan115.opentune.core

import kotlin.random.Random

/** The smallest random part, which gives the shortest wait. */
object Lowest : Random() {
    override fun nextBits(bitCount: Int) = 0
    override fun nextLong(until: Long) = 0L
}

/** A random part of half its size, which gives a wait its own time. */
object Middle : Random() {
    override fun nextBits(bitCount: Int) = 0
    override fun nextLong(until: Long) = until / 2
}

/** The largest random part, which gives the longest wait. */
object Highest : Random() {
    override fun nextBits(bitCount: Int) = 0
    override fun nextLong(until: Long) = until - 1
}
