package io.github.yyan115.opentune.core

import java.lang.management.ManagementFactory
import kotlin.reflect.KClass

/**
 * The rule that every fuzz test checks for one reader of the module: for any input the reader gives
 * a value or throws one of the failures that it declares, it ends, and it does not allocate a large
 * share of the memory. The failures that a reader declares are the ones that the app shows as what
 * they are, such as an answer that cannot be used. Any other exception is a fault of the reader,
 * and the fuzzer saves the input that causes it.
 *
 * The time of a read is limited by the test run, which gives up on an input that takes longer than
 * the limit of each input (see core/build.gradle.kts), and the memory of the run is limited by its
 * heap. The allocation of one read is limited here as well, so that an input of a few kilobytes
 * that makes a reader allocate a large array is found before it makes the run fail for lack of
 * memory.
 */
object Reader {
    /** The most that a read of one input may allocate, 32 MiB. */
    const val MAX_ALLOCATION = 32L * 1024 * 1024

    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    /** The failures of an answer of a service, a file or a connection. */
    val cleanFailures: Array<KClass<out Throwable>> = arrayOf(
        java.io.IOException::class,
        ServiceException::class,
        ProtectedStreamException::class,
        org.json.JSONException::class
    )

    /**
     * Runs [read]. It passes when [read] returns or throws one of [declared], and fails with any
     * other exception or with an allocation above the [budget], which is [MAX_ALLOCATION] for a
     * read of one input. A read of many requests gets more, and [budget] is asked after the read.
     */
    fun read(
        vararg declared: KClass<out Throwable>,
        budget: () -> Long = { MAX_ALLOCATION },
        read: () -> Any?
    ) {
        var allocated = allocation(declared, read)
        // The first read of a path loads and instruments the classes on it, which allocates
        // memory of its own. A reader that allocates for its input does so again.
        if (allocated > budget()) allocated = allocation(declared, read)
        check(allocated <= budget()) { "The read allocated $allocated bytes" }
    }

    private fun allocation(declared: Array<out KClass<out Throwable>>, read: () -> Any?): Long {
        val before = threads.currentThreadAllocatedBytes
        try {
            val _ = read()
        } catch (error: Throwable) {
            if (declared.none { it.isInstance(error) }) throw error
        }
        return threads.currentThreadAllocatedBytes - before
    }

    /**
     * [read] of [input], and nothing for no input. The fuzzer gives an empty input as null for a
     * test whose input is a text or bytes.
     */
    fun <T : Any> reading(
        input: T?,
        vararg declared: KClass<out Throwable>,
        budget: () -> Long = { MAX_ALLOCATION },
        read: (T) -> Any?
    ) {
        if (input != null) Reader.read(*declared, budget = budget) { read(input) }
    }

    /** [reading] of the text that [input] holds, read as UTF-8. */
    fun readingText(
        input: ByteArray?,
        vararg declared: KClass<out Throwable>,
        budget: () -> Long = { MAX_ALLOCATION },
        read: (String) -> Any?
    ) = reading(input, *declared, budget = budget) { read(text(it)) }

    /** The text of [bytes] from [from] on, read as UTF-8. */
    fun text(bytes: ByteArray, from: Int = 0) =
        if (from >= bytes.size) "" else String(bytes, from, bytes.size - from, Charsets.UTF_8)
}
