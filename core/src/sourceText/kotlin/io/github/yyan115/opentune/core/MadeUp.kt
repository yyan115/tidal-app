package io.github.yyan115.opentune.core

import kotlin.random.Random

/**
 * Made-up content for the tests that write data and read it back: texts with the signs that break
 * code that handles text, the largest numbers, and tracks and queues of any size. The seed and the
 * number of cases follow the run, as for the tests with generated input.
 */
object MadeUp {
    private fun setting(name: String) = System.getProperty(name) ?: System.getenv(name)
    val seed = setting("GENERATED_SEED")?.toLongOrNull() ?: 20261219L
    val factor = setting("GENERATED_FACTOR")?.toIntOrNull() ?: 1

    /** The number of cases for a test that has [times] cases in a normal run. */
    fun cases(times: Int) = times * factor

    /** Texts, each named for the failure message. */
    val signs: List<Pair<String, String>> = listOf(
        "empty" to "",
        "one space" to " ",
        "quotes" to "\"double\" and 'single' and a \\ backslash",
        "line breaks" to "first\nsecond\r\nthird\rfourth",
        "tab" to "a\tb\t",
        "emoji" to "play \uD83C\uDFB5 now \uD83D\uDE00\uD83D\uDC4D\uD83C\uDFFD",
        "right to left" to
            "\u05E2\u05D1\u05E8\u05D9\u05EA \u0627\u0644\u0639\u0631\u0628\u064A\u0629 mixed",
        "nul" to "before\u0000after\u0000",
        "controls" to "\u0001\u0002\u001F\u007F\u0085",
        "separators" to "line\u2028paragraph\u2029end",
        "markup" to "<b>&amp; \"x\" ]]> <!-- --> <![CDATA[ x ]]>",
        "json" to "{\"a\":[1,2,{\"b\":null}]}",
        "formats" to "100% " + '$' + "x " + '$' + "{y} %s %d",
        "byte order mark" to "\uFEFFstart",
        "combining" to "e\u0301 and n\u0303",
        "text of null" to "null",
        "long" to "x".repeat(10_000)
    )

    private val words = listOf("Night", "Walk", "Blue", "Hour", "Echo", "Rain", "Glass", "Ocean")

    /** A text of made-up words, or one of [signs] now and then. */
    fun text(random: Random): String = when (random.nextInt(6)) {
        0 -> signs.random(random).second
        1 -> ""
        else -> List(random.nextInt(1, 5)) { words.random(random) }.joinToString(" ")
    }

    private val numbers = listOf(0L, 1L, 2L, 255L, Int.MAX_VALUE.toLong(), Long.MAX_VALUE)
    private fun number(random: Random): Long =
        if (random.nextBoolean()) numbers.random(random) else random.nextLong(0, 1_000_000_000)

    private val gains = listOf(0.0, 1.0, -6.5, 1e-300, Double.MAX_VALUE, Double.MIN_VALUE)

    /** A track with every field filled with made-up content. */
    fun track(random: Random, number: Int = random.nextInt(0, Int.MAX_VALUE)) = Track(
        id = "$number",
        title = text(random),
        artist = text(random),
        album = text(random),
        albumId = text(random),
        artwork = if (random.nextBoolean()) null else "https://example.org/${random.nextInt()}.jpg",
        durationMs = number(random),
        explicit = random.nextBoolean(),
        localUri = if (random.nextBoolean()) null else "content://files/${random.nextInt()}",
        quality = if (random.nextBoolean()) null else "FLAC 24-bit 96 kHz",
        addedAt = number(random),
        artistId = "artist-$number",
        trackNumber = random.nextInt(0, Int.MAX_VALUE),
        discNumber = if (random.nextBoolean()) 0 else random.nextInt(1, Int.MAX_VALUE),
        albumArtist = text(random),
        replayGain = if (random.nextBoolean()) null else gains.random(random),
        peak = if (random.nextBoolean()) null else gains.random(random),
        tags = List(random.nextInt(0, 3)) { text(random) },
        ai = random.nextBoolean()
    )

    /** [count] tracks with different numbers. */
    fun tracks(random: Random, count: Int) = List(count) { track(random, it) }
}
