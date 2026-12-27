package io.github.yyan115.opentune.core

import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.arbitrary
import java.io.IOException
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * How many cases the generated tests make, and from which number the cases follow. A check of a
 * pull request makes the same cases each time, so that it does not fail over something that the
 * change did not cause. The run of the night makes others, and more of them. A failed test names
 * its number.
 */
object Generated {
    /**
     * A value of the run: a variable of the shell on the PC, or an argument of the test run on
     * Android, which DebugLogOnFailure hands over.
     */
    private fun setting(name: String) = System.getProperty(name) ?: System.getenv(name)
    private val seed = setting("GENERATED_SEED")?.toLongOrNull() ?: 20261219L
    private val factor = setting("GENERATED_FACTOR")?.toIntOrNull() ?: 1

    /**
     * An emulator is much slower than the PC, and the cases of the PC need no second run in full.
     */
    private val android = System.getProperty("java.vm.name") == "Dalvik"

    /**
     * The threads that try cases side by side. The computer that builds has several processors. An
     * emulator has little memory, and tries one case after the other.
     */
    val threads = if (android) 1 else Runtime.getRuntime().availableProcessors()

    /** The setting of a test with [times] cases on the PC and a tenth of them on Android. */
    @OptIn(ExperimentalKotest::class)
    fun cases(times: Int) = PropTestConfig(
        seed = seed,
        iterations = (if (android) (times / 10).coerceAtLeast(1) else times) * factor
    )

    /** The setting of a test that runs on Android only. */
    @OptIn(ExperimentalKotest::class)
    fun onAndroid(times: Int) = PropTestConfig(seed = seed, iterations = times * factor)
}

/**
 * Makes answers, addresses and files that are nearly right. An input of random signs is refused at
 * its first sign, so the cases start from a real one and change a few places: a value of another
 * kind, a missing field, a number out of range, a text that ends early.
 */
object Broken {
    private val texts = listOf(
        "", " ", "null", "0", "-1", "true", "[]", "{}",
        Char(0).toString(),
        Char(0xD83D).toString(), "ﷺ עברית", "../../etc", "https://", "https://[",
        "%zz", "NaN", "1e999", "2026-13-45T99:99", "x".repeat(9_000)
    )
    private val numbers = listOf<Any>(
        0, -1, 1, Int.MAX_VALUE, Int.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE,
        0.5, 1e300, -1e300
    )

    private fun value(random: Random): Any? = when (random.nextInt(7)) {
        0 -> null
        1 -> random.nextBoolean()
        2, 3 -> texts.random(random)
        4 -> numbers.random(random)
        5 -> emptyList<Any?>()
        else -> emptyMap<String, Any?>()
    }

    /** The value that [json] holds, as maps, lists, texts and numbers. */
    fun tree(json: Any?): Any? = when (json) {
        is JSONObject -> json.keys().asSequence().toList().associateWith { tree(json.opt(it)) }
        is JSONArray -> (0 until json.length()).map { tree(json.opt(it)) }
        JSONObject.NULL -> null
        else -> json
    }

    /** [tree] as the text of an answer. */
    fun text(tree: Any?): String = when (tree) {
        null -> "null"

        is Map<*, *> -> tree.entries.joinToString(",", "{", "}") { (name, value) ->
            quote(name.toString()) + ":" + text(value)
        }

        is List<*> -> tree.joinToString(",", "[", "]") { text(it) }

        is String -> quote(tree)

        else -> tree.toString()
    }

    private const val BACKSLASH = 92

    private fun quote(text: String) = buildString {
        append('"')
        for (sign in text) {
            if (sign == '"' || sign.code == BACKSLASH || sign < ' ') {
                append(Char(BACKSLASH)).append("u%04x".format(sign.code))
            } else {
                append(sign)
            }
        }
        append('"')
    }

    private fun size(tree: Any?): Int = 1 + when (tree) {
        is Map<*, *> -> tree.values.sumOf(::size)
        is List<*> -> tree.sumOf(::size)
        else -> 0
    }

    /**
     * [tree] with the value at [place] changed. The values are counted from the outside in, and the
     * outermost one has the place 0.
     */
    private fun change(tree: Any?, place: Int, random: Random): Any? {
        if (place == 0) return value(random)
        var left = place - 1
        if (tree is Map<*, *>) {
            val changed = LinkedHashMap<Any?, Any?>()
            for ((name, value) in tree) {
                val inside = size(value)
                if (left in 0 until inside) {
                    if (left > 0 || random.nextInt(3) > 0) {
                        changed[name] = change(value, left, random)
                    }
                } else {
                    changed[name] = value
                }
                left -= inside
            }
            return changed
        }
        if (tree is List<*>) {
            val changed = mutableListOf<Any?>()
            for (value in tree) {
                val inside = size(value)
                if (left in 0 until inside) {
                    if (left > 0 || random.nextInt(3) > 0) {
                        changed += change(value, left, random)
                    } else {
                        repeat(random.nextInt(4)) { changed += value }
                    }
                } else {
                    changed += value
                }
                left -= inside
            }
            return changed
        }
        return value(random)
    }

    private fun cut(text: String, random: Random): String = when (random.nextInt(6)) {
        0 -> text.take(random.nextInt(text.length + 1))

        1 -> if (text.isEmpty()) {
            text
        } else {
            random.nextInt(text.length).let { from ->
                text.removeRange(from, minOf(from + 1 + random.nextInt(20), text.length))
            }
        }

        2 -> random.nextInt(text.length + 1).let {
            text.take(it) + texts.random(random) + text.drop(it)
        }

        3 -> "<html><body>503 Service Unavailable</body></html>"

        4 -> "[".repeat(random.nextInt(1, 200)) + text

        else -> nested(if (random.nextBoolean()) "[" to "]" else "{\"a\":" to "}", random, text)
    }

    /**
     * [text] inside thousands of brackets, far deeper than any answer. A parser that reads them by
     * recursion, such as the one of Android, ends in a StackOverflowError, and that is no clean
     * error. Half of the cases close the brackets, which makes the text valid JSON.
     */
    private fun nested(brackets: Pair<String, String>, random: Random, text: String): String {
        val depth = random.nextInt(2_000, 50_000)
        return brackets.first.repeat(depth) + text +
            if (random.nextBoolean()) brackets.second.repeat(depth) else ""
    }

    /** Answers that differ from [answer] in one to four places. One in ten is no JSON any more. */
    fun answers(answer: Any?): Arb<String> = arbitrary { source ->
        val random = source.random
        var tree = answer
        repeat(random.nextInt(1, 5)) { tree = change(tree, random.nextInt(size(tree)), random) }
        text(tree).let { if (random.nextInt(10) == 0) cut(it, random) else it }
    }

    /** Texts that differ from one of [texts] in a few places. */
    fun texts(vararg texts: String): Arb<String> = arbitrary { source ->
        var text = texts.random(source.random)
        repeat(source.random.nextInt(1, 4)) { text = cut(text, source.random) }
        text
    }

    /**
     * Files that differ from [file] in a few bytes, end early, or hold a length that is far too
     * large.
     */
    fun files(file: ByteArray): Arb<ByteArray> = arbitrary { source ->
        val random = source.random
        var bytes = file.copyOf()
        repeat(random.nextInt(1, 6)) {
            if (bytes.isEmpty()) return@repeat
            val from = random.nextInt(bytes.size)
            when (random.nextInt(5)) {
                0 -> bytes = bytes.copyOf(from)

                1 -> bytes[from] = random.nextInt().toByte()

                2 -> for (at in from until minOf(from + 4, bytes.size)) {
                    bytes[at] = if (random.nextBoolean()) 0xFF.toByte() else 0x7F
                }

                3 -> for (at in from until minOf(from + 4, bytes.size)) bytes[at] = 0

                else ->
                    bytes = bytes.copyOf(from) + random.nextBytes(random.nextInt(40)) +
                        bytes.copyOfRange(from, bytes.size)
            }
        }
        bytes
    }

    /**
     * Whether the app shows [error] as what it is: no connection, an answer that cannot be used, or
     * a file that cannot be read.
     */
    fun isClean(error: Throwable): Boolean =
        error is IOException || error is ServiceException || error is ProtectedStreamException ||
            error is JSONException

    /**
     * Runs [read]. It gives a result or a clean error. Anything else, such as a crash of the
     * parser, fails with the start of [input].
     */
    inline fun readOrRefuse(input: () -> String, read: () -> Any?) {
        try {
            val _ = read()
        } catch (error: Throwable) {
            if (!isClean(error)) {
                throw AssertionError(
                    "${error.javaClass.name}: ${error.message?.take(
                        200
                    )} for ${input().take(1_500)}",
                    error
                )
            }
        }
    }
}
