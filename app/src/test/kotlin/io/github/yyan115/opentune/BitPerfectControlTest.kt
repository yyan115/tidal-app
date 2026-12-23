package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectRequest
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.ReportedDacs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bit-perfect setting that the app asks of Android, checked against devices that only write
 * down what is asked of them.
 */
class BitPerfectControlTest {
    private val stereo = 12
    private val dac = Dac(7, "DAC")
    private val other = Dac(8, "Other DAC")

    private class Port(var connected: List<Dac>, var playing: Dac?, val formats: List<DacFormat>) :
        MixerPort {
        /** What Android keeps: the format that was asked for each device. */
        val asked = mutableMapOf<Int, DacFormat>()
        var refuses = false

        /** Android says yes and keeps nothing, as a phone that drops the setting does. */
        var forgets = false
        var broken = false

        /** Android gives no answer about its devices at all. */
        var silent = false
        override fun connected(): List<Dac> {
            check(!silent) { "an empty list" }
            return connected
        }
        override fun playing(): Dac? {
            check(!silent) { "an empty list" }
            if (broken) throw IllegalStateException("audio service died")
            return playing
        }
        override fun offered(dac: Dac) = formats
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            if (!refuses && !forgets) {
                asked[dac.id] = format
            }
            return !refuses
        }
        override fun preferred(dac: Dac) = asked[dac.id]
        override fun clear(dac: Dac) {
            asked.remove(dac.id)
        }
    }

    private val formats =
        listOf(DacFormat(44_100, 16, 12), DacFormat(96_000, 24, 12), DacFormat(96_000, 32, 12))
    private fun port() = Port(listOf(dac, other), dac, formats)
    private val notes = mutableListOf<String>()
    private val reported = ReportedDacs()
    private fun control(port: Port, on: Boolean = true) =
        BitPerfectControl(port, { notes += it }, reported) { on }

    @Test fun aSettingThatAnEarlierRunLeftIsRemoved() {
        val port = port().apply {
            asked[dac.id] = formats[0]
            asked[other.id] = formats[1]
        }
        control(port).release()
        assertEquals(emptyMap<Int, DacFormat>(), port.asked)
        assertEquals(
            listOf(
                "bit-perfect setting removed from DAC",
                "bit-perfect setting removed from Other DAC"
            ),
            notes
        )
    }

    @Test fun asksForTheSongsOwnRateAndEveryBitAndReadsItBack() {
        val port = port()
        assertEquals(
            BitPerfectRequest.Granted(dac, DacFormat(96_000, 24, stereo)),
            control(port).request(96_000, stereo, 24)
        )
        assertEquals(mapOf(dac.id to DacFormat(96_000, 24, stereo)), port.asked)
        assertEquals(
            listOf(
                "bit-perfect requested: DAC, 24-bit 96 kHz",
                "bit-perfect confirmed by Android: 24-bit 96 kHz"
            ),
            notes
        )
    }

    @Test fun leavesNothingAskedWhenTheDeviceHasNoFormatForTheSong() {
        val port = port().apply { asked[dac.id] = formats[0] }
        assertEquals(
            BitPerfectRequest.Unavailable(dac, 16, 48_000),
            control(port).request(48_000, stereo, 16)
        )
        assertEquals(emptyMap<Int, DacFormat>(), port.asked)
        assertTrue(
            notes.toString(),
            "bit-perfect unavailable: no 16-bit 48 kHz format on DAC" in notes
        )
    }

    @Test fun leavesNothingAskedWhileTheSettingIsOffOrNoUsbDevicePlays() {
        val off = port().apply { asked[dac.id] = formats[0] }
        assertEquals(BitPerfectRequest.Off, control(off, on = false).request(96_000, stereo, 24))
        assertEquals(emptyMap<Int, DacFormat>(), off.asked)
        val speaker = port().apply {
            playing = null
            asked[dac.id] = formats[0]
        }
        assertEquals(BitPerfectRequest.Off, control(speaker).request(96_000, stereo, 24))
        assertEquals(emptyMap<Int, DacFormat>(), speaker.asked)
        assertTrue(notes.toString(), "bit-perfect off: no USB DAC plays" in notes)
    }

    @Test fun aRefusalIsReportedAndNeverCountedAsBitPerfect() {
        val result = control(port().apply { refuses = true }).request(96_000, stereo, 24)
        assertEquals(
            BitPerfectRequest.Refused(
                dac,
                DacFormat(96_000, 24, stereo),
                "Android refused the format"
            ),
            result
        )
    }

    @Test fun aFormatThatAndroidDoesNotKeepIsARefusal() {
        val result = control(port().apply { forgets = true }).request(96_000, stereo, 24)
        assertEquals(
            BitPerfectRequest.Refused(
                dac,
                DacFormat(96_000, 24, stereo),
                "Android holds no format"
            ),
            result
        )
        assertFalse(
            "A format that Android does not hold is never written down as confirmed",
            notes.any { it.startsWith("bit-perfect confirmed") }
        )
    }

    @Test fun anotherDeviceKeepsNoSetting() {
        val port = port().apply { asked[other.id] = formats[0] }
        val _ = control(port).request(96_000, stereo, 24)
        assertEquals(setOf(dac.id), port.asked.keys)
    }

    // Fixes: Songs not sent through Bit-perfect USB output in rare cases
    @Test fun aDeviceThatAndroidFailsToNameIsTheOneThatIsConnected() {
        val port = port().apply { broken = true }
        assertTrue("A song asks for a connection", control(port).wanted())
        assertEquals(
            BitPerfectRequest.Granted(dac, DacFormat(96_000, 24, stereo)),
            control(port).request(96_000, stereo, 24)
        )
        assertTrue(
            notes.toString(),
            "bit-perfect: Android failed to name the playing device: " +
                "IllegalStateException (audio service died)" in
                notes
        )
        assertEquals(
            "The song stops when the device takes no format for it",
            BitPerfectRequest.Unavailable(dac, 16, 48_000),
            control(port).request(48_000, stereo, 16)
        )
    }

    @Test fun anOutputStandsWhileAndroidHoldsItsFormat() {
        val port = port()
        val held = DacFormat(96_000, 24, stereo)
        val _ = control(port).request(96_000, stereo, 24)
        assertTrue("The format is held", control(port).stands(held))
        // Another player of the app asks for its own format.
        val _ = control(port).request(44_100, stereo, 16)
        assertFalse("Another format is held", control(port).stands(held))
        control(port).release()
        assertFalse("No format is held", control(port).stands(held))
        assertFalse("An output through the mixer, and a device plays", control(port).stands(null))
        assertTrue("The setting is off", control(port, on = false).stands(null))
        port.playing = null
        assertTrue("No device plays", control(port).stands(null))
        port.broken = true
        assertFalse("Android fails to name the device", control(port).stands(null))
    }

    @Test fun aSongPlaysAsUsualWhenTheCallFailsAndNoUsbDeviceIsConnected() {
        val port = port().apply {
            broken = true
            connected = emptyList()
        }
        assertFalse(control(port).wanted())
        assertEquals(BitPerfectRequest.Off, control(port).request(96_000, stereo, 24))
    }

    private fun unanswered(dac: Dac) = BitPerfectRequest.Refused(
        dac,
        DacFormat(96_000, 24, stereo),
        "Android gives no answer about its devices"
    )

    @Test fun whatAndroidReportedLastDecidesWhileItGivesNoAnswer() {
        val port = port().apply { silent = true }
        fun request() = control(port).request(96_000, stereo, 24)
        assertEquals(
            "Android has not said anything yet",
            unanswered(Dac(-1, "unknown device")),
            request()
        )
        assertNull("No device is known", control(port).connected())
        // The reports of devices that came and went.
        reported.came(other)
        assertEquals(unanswered(other), request())
        assertEquals(other, control(port).connected())
        reported.went(other)
        assertEquals(BitPerfectRequest.Off, request())
        assertNull(control(port).connected())
        // An answer takes the place of every report.
        port.silent = false
        assertEquals(dac, control(port).connected())
        port.silent = true
        assertEquals(unanswered(dac), request())
        assertTrue("A song asks for a connection", control(port).wanted())
        assertFalse("An output through the mixer", control(port).stands(null))
        assertEquals(
            "The setting is off",
            BitPerfectRequest.Off,
            control(port, on = false).let {
                it.request(96_000, stereo, 24)
            }
        )
        assertEquals("Nothing was asked of Android", emptyMap<Int, DacFormat>(), port.asked)
    }

    /** Android has no formats for a device that is gone from its list. */
    @Test fun aDeviceThatAndroidDoesNotListIsNotTakenForOneWithoutAFormat() {
        val port = port().apply { connected = listOf(other) }
        assertEquals(
            BitPerfectRequest.Refused(
                dac,
                DacFormat(48_000, 16, stereo),
                "Android gives no answer about its devices"
            ),
            control(port).request(48_000, stereo, 16)
        )
    }
}
