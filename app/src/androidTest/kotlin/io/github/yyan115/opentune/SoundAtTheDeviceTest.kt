package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.ui.MainViewModel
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
import org.junit.runner.RunWith

/**
 * The sound that Android takes from the app is the sound of the song, from its first sample to its
 * last one. The songs are FLAC, which is the format of every lossless stream and of most files, so
 * they pass the decoder of the phone. They come from files, and from the fake TIDAL as streams of
 * MP4 segments over DASH. Each test plays its songs one after another through the whole player, and
 * [SoundCheck] compares what the outputs of Android took with every sample of them. What is
 * compared is behind every change that the app makes to a sample.
 *
 * On a bit-perfect connection every sample arrives, behind 20 ms of silence.
 *
 * The output through the mixer of Android, with every effect off, gets every sample as well: a song
 * of 16 bits as whole numbers of 16 bits, and a song of 24 bits as float samples, which hold 24
 * bits exactly. One part cannot be the same: the player library fades in the first 20 ms of every
 * output that opens, and has no setting for that. A sample of that part is held to be no louder
 * than the one of the song. What Android does with the sound after that is outside the app: its
 * mixer converts it to the rate of the phone and adds the sound of other apps and the volume.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SoundAtTheDeviceTest {
    @get:Rule(order = -5)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val tidal = FakeTidal()

    /**
     * A device that takes each rate in one way or two, so that songs of 16 bits arrive with 16, 24
     * and 32 bits, and songs of 24 bits with 24 and 32.
     */
    @get:Rule(order = -2)
    val dac = MadeUpDac(
        44_100 to 16,
        44_100 to 24,
        48_000 to 16,
        48_000 to 24,
        88_200 to 24,
        96_000 to 24,
        96_000 to 32,
        176_400 to 32,
        192_000 to 32
    )

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val outputs = CopyOnWriteArrayList<RecordedOutput>()
    private val files = mutableListOf<File>()
    private val streams = mutableMapOf<String, FlacStream>()

    /** A song with the track that plays it. */
    private class Song(val sound: KnownSong, val track: Track)

    /** Whether the queue came to its end, and the faults that the app wrote until then. */
    private var ended = false
    private var faults = emptyList<String>()

    @Before fun prepare() {
        app.audioOutputs = { output -> RecordedOutput(output).also { outputs += it } }
        OutputPolicy.state.clear()
        compose.runOnIdle { model.clearQueue() }
        compose.awaitThePlayer(model)
    }

    @After fun restore() {
        compose.runOnIdle {
            app.outputStopped.value = null
            model.stopPlayback()
            model.settings { it.copy(offline = false, bitPerfect = false) }
        }
        app.audioOutputs = { it }
        files.forEach(File::delete)
    }

    /** Puts [content] on the phone as a file of [sound]. */
    private fun file(sound: KnownSong, content: ByteArray): Song {
        val file = File(app.filesDir, "sound-${files.size}.flac")
        files += file
        file.writeBytes(content)
        val track = Track(
            "local:sound-${files.size}",
            sound.title,
            "Sound checks",
            localUri = Uri.fromFile(file).toString(),
            durationMs = sound.frames * 1_000L / sound.rate
        )
        app.library.save(track)
        return Song(sound, track)
    }

    /** A song of a little more than [seconds], whose last block is a part of one. */
    private fun sound(bits: Int, rate: Int, seconds: Int = 1): KnownSong {
        val number = files.size + streams.size + 1
        val frames = rate * seconds + 7
        return KnownSong.madeUp("song $number ($bits-bit $rate Hz)", bits, rate, frames, number)
    }

    private fun file(bits: Int, rate: Int): Song {
        val sound = sound(bits, rate)
        return file(sound, SongFiles.flac(bits, rate, sound.frames, sound.sample))
    }

    /** A song of TIDAL, whose stream has the files of its own under its id. */
    private fun stream(bits: Int, rate: Int, seconds: Int = 1): Song {
        val sound = sound(bits, rate, seconds)
        val id = "${4_400_000 + streams.size}"
        val stream = FlacStream(SongFiles.flac(bits, rate, sound.frames, sound.sample))
        streams[id] = stream
        stream.files().forEach { (name, content) -> tidal.audio["$id/$name"] = content }
        tidal.manifestFor = { streams[it]?.manifest("${tidal.audioAddress}$it/") }
        val length = sound.frames * 1_000L / rate
        return Song(sound, Track(id, sound.title, "Sound checks", durationMs = length))
    }

    /**
     * A FLAC file that a real encoder made, of 24 bits at 48 kHz, whose samples are predicted and
     * packed. The WAV file of the same recording has the samples as they are.
     */
    private fun encoded(): Song {
        fun asset(name: String) = InstrumentationRegistry.getInstrumentation().context.assets
            .open(name).use { it.readBytes() }
        val wav = asset("table-wav24.wav")
        val name = "data".toByteArray()
        val start = (12 until wav.size step 2).first { at ->
            name.indices.all { wav[at + it] == name[it] }
        } + 8
        val data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val frames = (wav.size - start) / 6
        val sound = KnownSong("the encoded song (24-bit 48000 Hz)", 24, 48_000, frames) { index ->
            data.position(start + index * 3)
            SoundCheck.int24(data)
        }
        return file(sound, asset("table-flac24.flac"))
    }

    /**
     * Plays [songs] one after another to the end of the last one, with every effect off. [during]
     * runs when they have started.
     */
    private fun play(songs: List<Song>, bitPerfect: Boolean, during: () -> Unit = {}) {
        compose.runOnIdle {
            model.settings {
                it.copy(
                    offline = streams.isEmpty(),
                    welcomeDone = true,
                    setupPending = false,
                    visualizer = false,
                    equalizer = false,
                    normalization = "off",
                    bitPerfect = bitPerfect
                )
            }
        }
        val since = System.currentTimeMillis()
        fun lines() = app.debugLog.entries().filter { it.at >= since }
        compose.runOnIdle { model.play(songs.map { it.track }, 0, "", shuffle = false) }
        during()
        // The comparison says where the sound broke off when the queue does not come to its end.
        ended = runCatching {
            compose.waitUntil(30_000) {
                app.outputStopped.value != null || lines().any { it.text == "queue ended" }
            }
        }.isSuccess
        faults = lines().filter { it.category == DebugLog.Category.ERROR }.map { it.text }
    }

    private fun RecordedOutput.sound() = TakenSound(bytes(), encoding, rate)

    /** Plays [songs], and compares what each output took with the songs that belong to it. */
    private fun assertSound(songs: List<Song>, bitPerfect: Boolean, formats: List<Pair<Int, Int>>) {
        play(songs, bitPerfect)
        val start = if (bitPerfect) SoundCheck.Start.SILENCE else SoundCheck.Start.FADE
        val differences = outputsOf(songs.map { it.sound }).mapIndexedNotNull { index, sounds ->
            outputs.getOrNull(index)?.let { SoundCheck.difference(it.sound(), sounds, start) }
        }
        assertTrue(
            differences.joinToString("\n") + "\nFaults in the log: $faults",
            differences.isEmpty()
        )
        assertEquals(
            "The encoding and the rate of each output. Faults in the log: $faults",
            formats,
            outputs.map { it.encoding to it.rate }
        )
        assertTrue("The queue did not come to its end. Faults in the log: $faults", ended)
        val volumes = outputs.flatMap { it.volumes }.toSet()
        assertEquals("The volumes of the outputs", setOf(1f), volumes)
    }

    /** The songs of each output. A song goes on in the output of one that has the same format. */
    private fun outputsOf(songs: List<KnownSong>): List<List<KnownSong>> {
        val outputs = mutableListOf<MutableList<KnownSong>>()
        for (song in songs) {
            val before = outputs.lastOrNull()?.last()
            if (before != null && before.bits == song.bits && before.rate == song.rate) {
                outputs.last() += song
            } else {
                outputs += mutableListOf(song)
            }
        }
        return outputs
    }

    @Test fun everySampleOf16BitFlacFilesReachesABitPerfectDevice() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        val rates = listOf(44_100, 44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
        assertSound(
            rates.map { file(16, it) },
            bitPerfect = true,
            formats = listOf(
                C.ENCODING_PCM_16BIT to 44_100,
                C.ENCODING_PCM_16BIT to 48_000,
                C.ENCODING_PCM_24BIT to 88_200,
                C.ENCODING_PCM_24BIT to 96_000,
                C.ENCODING_PCM_32BIT to 176_400,
                C.ENCODING_PCM_32BIT to 192_000
            )
        )
    }

    @Test fun everySampleOf24BitFlacFilesReachesABitPerfectDevice() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        val rates = listOf(48_000, 44_100, 88_200, 96_000, 176_400, 192_000)
        assertSound(
            listOf(encoded()) + rates.map { file(24, it) },
            bitPerfect = true,
            formats = listOf(
                C.ENCODING_PCM_24BIT to 48_000,
                C.ENCODING_PCM_24BIT to 44_100,
                C.ENCODING_PCM_24BIT to 88_200,
                C.ENCODING_PCM_24BIT to 96_000,
                C.ENCODING_PCM_32BIT to 176_400,
                C.ENCODING_PCM_32BIT to 192_000
            )
        )
    }

    @Test fun everySampleOfAStreamReachesABitPerfectDevice() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        val rates = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
        assertSound(
            listOf(stream(16, 44_100), stream(16, 44_100)) + rates.map { stream(24, it) },
            bitPerfect = true,
            formats = listOf(
                C.ENCODING_PCM_16BIT to 44_100,
                C.ENCODING_PCM_24BIT to 44_100,
                C.ENCODING_PCM_24BIT to 48_000,
                C.ENCODING_PCM_24BIT to 88_200,
                C.ENCODING_PCM_24BIT to 96_000,
                C.ENCODING_PCM_32BIT to 176_400,
                C.ENCODING_PCM_32BIT to 192_000
            )
        )
    }

    /** A seek opens a new output, and the decoder starts again inside the song. */
    @Test fun aStreamGoesOnWithItsOwnSamplesAfterASeek() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        // Long enough that it still plays when it has passed the place of the seek.
        val song = stream(24, 96_000, seconds = 5)
        play(listOf(song), bitPerfect = true) {
            compose.waitUntil(20_000) {
                outputs.isNotEmpty() && model.state.value.playback.playing
            }
            compose.seekFromElsewhere(model, 500)
        }
        assertTrue("The queue did not come to its end. Faults in the log: $faults", ended)
        assertEquals("Outputs, one before the seek and one after it", 2, outputs.size)
        // The player goes on with the first block that starts after the position, which is frame
        // 48,000. A block has 4,096 frames.
        val rest = listOf(song.sound.from(12 * 4_096))
        val after = outputs.last().sound()
        val difference = SoundCheck.difference(after, rest, SoundCheck.Start.SILENCE)
        assertTrue("$difference", difference == null)
    }

    /** Files and streams in turn, and a stream runs into a file of the same format. */
    @Test fun everySampleReachesTheMixerOfAndroidAfterAFadeOf20Ms() = assertSound(
        listOf(
            stream(16, 44_100),
            file(16, 44_100),
            encoded(),
            stream(24, 96_000),
            file(24, 192_000)
        ),
        bitPerfect = false,
        formats = listOf(
            C.ENCODING_PCM_16BIT to 44_100,
            C.ENCODING_PCM_FLOAT to 48_000,
            C.ENCODING_PCM_FLOAT to 96_000,
            C.ENCODING_PCM_FLOAT to 192_000
        )
    )
}
