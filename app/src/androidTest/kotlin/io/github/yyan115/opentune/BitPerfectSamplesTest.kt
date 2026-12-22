package io.github.yyan115.opentune

import android.media.AudioFormat
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * On a bit-perfect connection the device gets the samples of the song and nothing else. The test
 * writes songs whose samples it knows, plays them through the whole player to a made up USB DAC,
 * and compares what the output of the player library writes with the samples of the file: from the
 * first one, after a seek, where one song runs into the next, and after a change of format.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BitPerfectSamplesTest {
    /**
     * A USB DAC that takes 16 bits at 48 kHz and 24 bits at 96 kHz. Android holds whatever format
     * the app asks for, and the audio goes to the output of this phone.
     */
    private class MadeUpDac : MixerPort {
        private val dac = Dac(98, "Made up DAC")

        @Volatile private var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac
        override fun offered(dac: Dac) = listOf(
            DacFormat(48_000, 16, AudioFormat.CHANNEL_OUT_STEREO),
            DacFormat(96_000, 24, AudioFormat.CHANNEL_OUT_STEREO)
        )
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    /** Writes down every byte that the output takes from the player library. */
    private class Recording(output: AudioOutput) : ForwardingAudioOutput(output) {
        private val taken = ByteArrayOutputStream()

        override fun write(
            buffer: ByteBuffer,
            encodedAccessUnitCount: Int,
            presentationTimeUs: Long
        ): Boolean {
            val offered = buffer.duplicate()
            val done = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
            val bytes = ByteArray(buffer.position() - offered.position())
            offered.get(bytes)
            synchronized(taken) { taken.write(bytes) }
            return done
        }

        fun bytes(): ByteArray = synchronized(taken) { taken.toByteArray() }
    }

    /** A song of two channels whose samples follow a rule. [bits] is 16 or 24. */
    private class Song(val bits: Int, val rate: Int, val frames: Int, private val seed: Int) {
        lateinit var track: Track

        // Every sample differs from the one before it and is far from silence most of the time, so
        // a sample that was faded, moved or left out shows.
        fun sample(index: Int): Int {
            val span = if (bits == 16) 60_001 else 12_000_001
            return ((index.toLong() * 7_919 + seed) % span).toInt() - span / 2
        }

        fun file(): ByteArray {
            val width = bits / 8
            val data = ByteBuffer.allocate(44 + frames * 2 * width).order(ByteOrder.LITTLE_ENDIAN)
            data.put("RIFF".toByteArray()).putInt(36 + frames * 2 * width)
            data.put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate)
            data.putInt(rate * 2 * width).putShort((2 * width).toShort()).putShort(bits.toShort())
            data.put("data".toByteArray()).putInt(frames * 2 * width)
            for (index in 0 until frames * 2) {
                val value = sample(index)
                data.put(value.toByte()).put((value shr 8).toByte())
                if (bits == 24) data.put((value shr 16).toByte())
            }
            return data.array()
        }

        /**
         * The samples that the library writes for this song: whole numbers for 16 bits, and float
         * samples for 24 bits, which the output below turns into whole numbers of 24 bits again.
         */
        fun written(bytes: ByteArray): IntArray {
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return if (bits == 16) {
                IntArray(bytes.size / 2) { data.getShort().toInt() }
            } else {
                IntArray(bytes.size / 4) { Math.round(data.getFloat() * 8_388_608f) }
            }
        }

        /** The samples of the silence that comes before the first audio of a new output. */
        val lead get() = rate / 50 * 2
    }

    private val dac = MadeUpDac()

    /**
     * The service reads what Android offers when it starts, so the device is there before the
     * screen connects to it.
     */
    @get:Rule(order = -2)
    val device = object : ExternalResource() {
        private val app
            get() = InstrumentationRegistry.getInstrumentation()
                .targetContext.applicationContext as OpenTuneApp
        override fun before() {
            app.mixerPort = dac
        }
        override fun after() {
            app.mixerPort = null
        }
    }

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val recordings = CopyOnWriteArrayList<Recording>()
    private val songs = mutableListOf<Song>()

    @Before fun prepare() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        app.audioOutputs = { output -> Recording(output).also { recordings += it } }
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    offline = true,
                    welcomeDone = true,
                    setupPending = false,
                    visualizer = false,
                    equalizer = false,
                    normalization = "off",
                    bitPerfect = true
                )
            }
        }
    }

    @After fun restore() {
        compose.runOnIdle {
            app.outputStopped.value = null
            model.stopPlayback()
            model.settings { it.copy(offline = false, bitPerfect = false) }
        }
        app.audioOutputs = { it }
        songs.forEach {
            app.library.removeLocal(it.track.id)
            File(app.filesDir, "samples-${it.bits}-${it.rate}-${songs.indexOf(it)}.wav").delete()
        }
    }

    private fun song(bits: Int, rate: Int, seconds: Int): Song {
        val song = Song(bits, rate, rate * seconds, seed = 1_000 + songs.size * 37)
        val file = File(app.filesDir, "samples-$bits-$rate-${songs.size}.wav")
        file.writeBytes(song.file())
        song.track = Track(
            "local:samples-${songs.size}",
            "Samples ${songs.size}",
            "Bit-perfect checks",
            localUri = Uri.fromFile(file).toString(),
            durationMs = seconds * 1_000L
        ).also(app.library::save)
        songs += song
        return song
    }

    /** Waits until output number [output] has taken [samples] samples of [song], and gives them. */
    private fun written(song: Song, output: Int, samples: Int): IntArray {
        compose.waitUntil(40_000) {
            recordings.size > output && song.written(recordings[output].bytes()).size >= samples
        }
        return song.written(recordings[output].bytes())
    }

    /** The output begins with silence as long as the fade of the library, and nothing else. */
    private fun assertLead(song: Song, written: IntArray) {
        val lead = written.take(song.lead)
        assertTrue(
            "The output begins with ${song.lead / 2} frames of silence, and it began with " +
                lead.take(8),
            lead.all { it == 0 }
        )
    }

    /** [count] samples of [written] from [at] on are the samples of [song] from [from] on. */
    private fun assertSamples(song: Song, written: IntArray, at: Int, from: Int, count: Int) {
        for (index in 0 until count) {
            if (written[at + index] != song.sample(from + index)) {
                throw AssertionError(
                    "Sample ${from + index} of the ${song.bits}-bit song is " +
                        "${song.sample(
                            from + index
                        )}, and the output got ${written[at + index]}. " +
                        "$index samples before it were right."
                )
            }
        }
    }

    private fun fromTheFirstSampleAndAfterASeek(bits: Int, rate: Int) {
        val song = song(bits, rate, seconds = 6)
        compose.runOnIdle { model.play(listOf(song.track)) }
        val second = rate * 2
        val start = written(song, output = 0, samples = song.lead + second)
        assertLead(song, start)
        assertSamples(song, start, at = song.lead, from = 0, count = second)
        // A seek opens a new output, which the library fades in again.
        compose.runOnIdle { model.seek(3_000) }
        val after = written(song, output = 1, samples = song.lead + second)
        assertLead(song, after)
        // The player starts at the frame of the position, or a few frames from it.
        val expected = rate * 3 * 2
        val from = (expected - 2 * 480..expected + 2 * 480 step 2).firstOrNull { candidate ->
            (0 until 64).all { after[song.lead + it] == song.sample(candidate + it) }
        }
        assertTrue("The audio after the seek is no part of the song near 3 s", from != null)
        assertSamples(song, after, at = song.lead, from = checkNotNull(from), count = second)
    }

    // Fixes: Fade-in at the start of a song on Bit-perfect USB output
    @Test fun aSongOf16BitsReachesTheDeviceUnchangedFromItsFirstSampleAndAfterASeek() =
        fromTheFirstSampleAndAfterASeek(bits = 16, rate = 48_000)

    // Fixes: Fade-in at the start of a song on Bit-perfect USB output
    @Test fun aSongOf24BitsReachesTheDeviceUnchangedFromItsFirstSampleAndAfterASeek() {
        fromTheFirstSampleAndAfterASeek(bits = 24, rate = 96_000)
    }

    /**
     * Two songs of the same format share one output. The second one follows the last sample of the
     * first one, with no silence between them.
     */
    @Test fun aSongRunsIntoTheNextOneOfTheSameFormatWithNothingBetween() {
        val first = song(16, 48_000, seconds = 2)
        val next = song(16, 48_000, seconds = 2)
        compose.runOnIdle { model.play(listOf(first.track, next.track)) }
        val all = first.frames * 2
        val written = written(first, output = 0, samples = first.lead + all + 48_000)
        assertLead(first, written)
        assertSamples(first, written, at = first.lead, from = 0, count = all)
        assertSamples(next, written, at = first.lead + all, from = 0, count = 48_000)
        assertEquals("Both songs used one output", 1, recordings.size)
    }

    /**
     * A song of another format gets a new output. The first song keeps its end, and the second one
     * is unchanged from its first sample.
     */
    @Test fun aSongOfAnotherFormatKeepsItsFirstSamplesAndTheSongBeforeItKeepsItsEnd() {
        val first = song(16, 48_000, seconds = 2)
        val next = song(24, 96_000, seconds = 3)
        compose.runOnIdle { model.play(listOf(first.track, next.track)) }
        val start = written(next, output = 1, samples = next.lead + 96_000)
        assertLead(next, start)
        assertSamples(next, start, at = next.lead, from = 0, count = 96_000)
        val before = first.written(recordings[0].bytes())
        assertEquals(
            "The first song is there to its last sample",
            first.lead + first.frames * 2,
            before.size
        )
        assertLead(first, before)
        assertSamples(first, before, at = first.lead, from = 0, count = first.frames * 2)
    }
}
