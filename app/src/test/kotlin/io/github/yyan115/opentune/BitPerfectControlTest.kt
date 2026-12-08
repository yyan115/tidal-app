package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The bit-perfect setting that the app asks of Android, checked against devices that only write down what is asked of them. */
class BitPerfectControlTest {
    private val stereo = 12
    private val dac = Dac(7, "DAC")
    private val other = Dac(8, "Other DAC")

    private class Port(var connected: List<Dac>, var playing: Dac?, val formats: List<DacFormat>) : MixerPort {
        /** What Android keeps: the format that was asked for each device. */
        val asked = mutableMapOf<Int, DacFormat>()
        var refuses = false
        override fun connected() = connected
        override fun playing() = playing
        override fun offered(dac: Dac) = formats
        override fun prefer(dac: Dac, format: DacFormat): Boolean { if (!refuses) asked[dac.id] = format; return !refuses }
        override fun clear(dac: Dac) { asked.remove(dac.id) }
    }

    private val formats = listOf(DacFormat(44_100, 16, 12), DacFormat(96_000, 24, 12), DacFormat(96_000, 32, 12))
    private fun port() = Port(listOf(dac, other), dac, formats)

    @Test fun aSettingThatAnEarlierRunLeftIsRemoved() {
        val port = port().apply { asked[dac.id] = formats[0]; asked[other.id] = formats[1] }
        BitPerfectControl(port) { true }.release()
        assertEquals(emptyMap<Int, DacFormat>(), port.asked)
    }

    @Test fun asksForTheSongsOwnRateAndEveryBit() {
        val port = port()
        assertEquals(DacFormat(96_000, 24, stereo), BitPerfectControl(port) { true }.prepare(96_000, stereo, 24))
        assertEquals(mapOf(dac.id to DacFormat(96_000, 24, stereo)), port.asked)
    }

    @Test fun leavesNothingAskedWhenTheDeviceHasNoFormatForTheSong() {
        val port = port().apply { asked[dac.id] = formats[0] }
        assertNull(BitPerfectControl(port) { true }.prepare(48_000, stereo, 16))
        assertEquals(emptyMap<Int, DacFormat>(), port.asked)
    }

    @Test fun leavesNothingAskedWhileTheSettingIsOffOrNoUsbDevicePlays() {
        val off = port().apply { asked[dac.id] = formats[0] }
        assertNull(BitPerfectControl(off) { false }.prepare(96_000, stereo, 24))
        assertEquals(emptyMap<Int, DacFormat>(), off.asked)
        val speaker = port().apply { playing = null; asked[dac.id] = formats[0] }
        assertNull(BitPerfectControl(speaker) { true }.prepare(96_000, stereo, 24))
        assertEquals(emptyMap<Int, DacFormat>(), speaker.asked)
    }

    @Test fun aRefusalIsNotCountedAsBitPerfect() {
        val port = port().apply { refuses = true }
        assertNull(BitPerfectControl(port) { true }.prepare(96_000, stereo, 24))
    }

    @Test fun anotherDeviceKeepsNoSetting() {
        val port = port().apply { asked[other.id] = formats[0] }
        BitPerfectControl(port) { true }.prepare(96_000, stereo, 24)
        assertEquals(setOf(dac.id), port.asked.keys)
    }
}
