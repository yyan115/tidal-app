package io.github.yyan115.opentune

import kotlin.random.Random

/** A random part of half its size, which gives a wait its own time. */
object HalfRandom : Random() {
    override fun nextBits(bitCount: Int) = 0
    override fun nextLong(until: Long) = until / 2
}
