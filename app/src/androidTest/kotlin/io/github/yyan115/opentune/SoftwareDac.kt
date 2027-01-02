package io.github.yyan115.opentune

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The USB DAC in software that a job of every night connects (see `scripts/usb_dac`). It writes
 * what it plays into a file for each start of the sound, and into a log where Android was late.
 */
object SoftwareDac {
    private const val PLAYED = "/data/local/tmp/usb-dac/played"

    private fun shell(command: String): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).use { it.readBytes() }

    /** The 16-bit samples of both channels since the sound started last. */
    fun heard(): ShortArray {
        val name = shell("ls $PLAYED").decodeToString().lines().last { it.endsWith(".raw") }
        val samples = ByteBuffer.wrap(shell("cat $PLAYED/$name")).order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
        return ShortArray(samples.remaining()).also(samples::get)
    }

    /**
     * The places in [heard] at which Android brought the next samples too late, as on an emulator
     * that stands still.
     */
    fun late(): List<Int> {
        val events = shell("cat $PLAYED/events.txt").decodeToString().lines()
        return events.drop(events.indexOfLast { " start " in it } + 1)
            .mapNotNull { it.substringAfter(" at byte ", "").toIntOrNull()?.div(2) }
    }

    /** The place in [heard] of the first sample after the silence at the start. */
    fun first(heard: ShortArray): Int = heard.indexOfFirst { it.toInt() != 0 } / 2 * 2

    /** The places in [heard] at which the next sample is not the next one of [song]. */
    fun breaks(heard: ShortArray, song: (Int) -> Int): List<Int> {
        var at = first(heard)
        var next = place(heard, at, 0, song)
        val breaks = mutableListOf<Int>()
        while (at < heard.size) {
            if (heard[at].toInt() != song(next)) {
                breaks += at
                next = place(heard, at, next, song)
            }
            at++
            next++
        }
        return breaks
    }

    /** The place of the samples from [at] on in [song], which is the one nearest to [expected]. */
    private fun place(heard: ShortArray, at: Int, expected: Int, song: (Int) -> Int): Int {
        val some = at until minOf(at + 32, heard.size)
        return checkNotNull(
            (0..96_000 step 2).asSequence()
                .flatMap { sequenceOf(expected + it, expected - it) }
                .firstOrNull { from ->
                    from >= 0 && some.all { heard[it].toInt() == song(from + it - at) }
                }
        ) { "Sample $at of the DAC is ${heard[at]}, and the song has ${song(expected)} there" }
    }
}
