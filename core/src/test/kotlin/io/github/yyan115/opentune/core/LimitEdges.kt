package io.github.yyan115.opentune.core

/** The values to test a limit at: nothing, one, the limit itself and one above it. */
internal fun edges(limit: Int) = listOf(0, 1, limit, limit + 1)

/** The values to test a limit at: nothing, one, the limit itself and one above it. */
internal fun edges(limit: Long) = listOf(0L, 1L, limit, limit + 1)
