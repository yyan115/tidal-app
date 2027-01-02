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

    /** How often Android brought the samples too late, as on an emulator that stands still. */
    fun late(): Int = shell("cat $PLAYED/events.txt").decodeToString().lines()
        .count { " late by " in it }

    /**
     * How often samples of the song are missing in [heard]. Every other sample after the silence at
     * the start has to be the one of [song] that follows the sample before it.
     */
    fun holes(heard: ShortArray, song: (Int) -> Int): Int {
        var at = heard.indexOfFirst { it.toInt() != 0 } / 2 * 2
        var next = 0
        var holes = 0
        while (at < heard.size) {
            if (heard[at].toInt() != song(next)) {
                val rest = at until minOf(at + 32, heard.size)
                next = checkNotNull(
                    (next until next + 96_000 step 2).firstOrNull { from ->
                        rest.all { heard[it].toInt() == song(from + it - at) }
                    }
                ) { "Sample $at of the DAC is ${heard[at]}, and the song has ${song(next)} there" }
                holes++
            }
            at++
            next++
        }
        return holes
    }
}
