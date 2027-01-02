package io.github.yyan115.opentune

import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.OutputFormat
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.playback.OutputReads
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * The output after songs of different kinds follow each other. A listener goes forward, goes back
 * and jumps around in one queue, and the output of every song must be right, whatever played before
 * it. A reporter of loud and fast sound found that a song played fine the first time and was
 * garbled after other songs had played, so a test that plays each kind of file once, on a fresh
 * player, cannot show that kind of fault.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OutputSequenceTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private class Kind(val asset: String, val mime: String?, val highResolution: Boolean)

    private val kinds = listOf(
        Kind("music-clip.flac", "audio/flac", false),
        Kind("table-flac24.flac", "audio/flac", true),
        Kind("table-aac.m4a", "audio/mp4a-latm", false),
        Kind("table-wav24.wav", null, true),
        Kind("table-mp3.mp3", "audio/mpeg", false),
        Kind("night-walk.flac", "audio/flac", true),
        Kind("table-wav16.wav", null, false)
    )
    private lateinit var queue: List<Pair<Kind, Track>>

    private fun canDecode(mime: String?) = mime == null || android.media.MediaCodecList(
        android.media.MediaCodecList.REGULAR_CODECS
    ).codecInfos.any { info ->
        !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
    }

    /** The songs are in the library before the screen starts, so its first reading has them. */
    @get:Rule(order = -1)
    val songs = object : ExternalResource() {
        override fun before() {
            queue = kinds.filter { canDecode(it.mime) }.map { kind ->
                val file = File(app.filesDir, "sequence-${kind.asset}")
                InstrumentationRegistry.getInstrumentation().context.assets.open(
                    kind.asset
                ).use { input -> file.outputStream().use(input::copyTo) }
                val track = Track(
                    "local:sequence-${kind.asset}",
                    kind.asset,
                    "Sequence",
                    "Local audio checks",
                    durationMs = 12_000,
                    localUri = Uri.fromFile(file).toString(),
                    quality = "test"
                )
                app.library.save(track)
                kind to track
            }
        }
    }

    @Before fun prepare() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    theme = "dark",
                    offline = false,
                    welcomeDone = true,
                    visualizer = false,
                    bitPerfect = false,
                    normalization = "off",
                    equalizer = false
                )
            }
        }
        OutputPolicy.state.clear()
        assumeTrue("The system decodes too few kinds of file for a sequence", queue.size >= 4)
        compose.waitUntil(10_000) { model.state.value.local.size >= queue.size }
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        repeatMode(Player.REPEAT_MODE_OFF)
        compose.runOnIdle { model.stopPlayback() }
        OutputPolicy.state.clear()
        if (::queue.isInitialized) queue.forEach { app.library.removeLocal(it.second.id) }
    }

    private fun repeatMode(mode: Int) {
        while (model.state.value.playback.repeat != mode) {
            val was = model.state.value.playback.repeat
            compose.runOnIdle { model.toggleRepeat() }
            compose.waitUntil(10_000) { model.state.value.playback.repeat != was }
        }
    }

    private val failures = mutableListOf<String>()

    private var lastIndex = -1

    /**
     * Gives the command of a step and waits until the song of [index] is heard, and checks the
     * output against the kind of file. Right after a change of song the output of the old song can
     * still be the one that opened last. The player opens an output when it starts a song, so a
     * change to another song waits for a new output. A song that starts again, such as a jump to
     * the song that plays, can go on with the output that it has.
     *
     * A song can fail before its output opens. When it is skipped then, the output belongs to the
     * next one. So the song is read again with the output, and a failure names what the player
     * wrote about its errors.
     */
    private fun heard(index: Int, step: String, command: () -> Unit) {
        val began = System.currentTimeMillis()
        val known = failures.size
        val opened = outputs.opened
        val played = outputs.playedMs()
        compose.runOnIdle(command)
        val (kind, track) = queue[index]
        compose.waitUntil(25_000) {
            model.state.value.playback.track?.id == track.id && model.state.value.playback.playing
        }
        if (index != lastIndex) {
            try {
                compose.waitUntil(10_000) { outputs.opened > opened }
            } catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
                failures += "$step, ${kind.asset}: the player opened no output for the song"
            }
        }
        compose.waitUntil(10_000) {
            outputs.playedMs() > 300 + if (outputs.opened > opened) 0 else played
        }
        lastIndex = index
        val allowed = if (kind.highResolution) {
            setOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)
        } else {
            setOf(C.ENCODING_PCM_16BIT)
        }
        if (OutputFormat.encoding !in allowed) {
            failures +=
                "$step, ${kind.asset}: the output uses encoding ${OutputFormat.encoding}, allowed are $allowed"
        }
        if (!OutputPolicy.state.floatAllowed) {
            failures +=
                "$step, ${kind.asset}: the check blocked the output: ${OutputPolicy.state.blockedReason}"
        }
        val playback = model.state.value.playback
        if (playback.error != null) {
            failures += "$step, ${kind.asset}: the player reports ${playback.error}"
        }
        if (playback.track?.id != track.id) {
            failures += "$step, ${kind.asset}: the player went on to ${playback.track?.title}"
        }
        if (failures.size > known) {
            failures += app.debugLog.entries().filter {
                it.at >= began && it.text.startsWith(Fault.PLAYBACK_ERROR.text)
            }.map { "$step, ${kind.asset}: ${it.text}" }
        }
    }

    @Test fun everySongIsRightAfterEveryOtherKindOfSong() {
        // The short songs last one and a half seconds, and the screen reads the position twice a
        // second. Each song repeats until the test has seen it play.
        repeatMode(Player.REPEAT_MODE_ONE)
        heard(0, "start") { model.play(queue.map { it.second }, 0, "", shuffle = false) }
        for (index in 1..queue.lastIndex) heard(index, "forward to $index") { model.next() }
        // Back through the whole queue. A press of Previous within three seconds goes to the song
        // before.
        for (index in queue.lastIndex - 1 downTo 0) {
            heard(index, "back to $index") { model.previous() }
        }
        // Jumps between kinds, the same song twice in a row and songs that came before.
        val jumps = listOf(2, 0, 3, 1, 3, 5.coerceAtMost(queue.lastIndex), 2, 2, 0)
        for (jump in jumps) heard(jump, "jump to $jump") { model.jumpTo(jump) }
        assertTrue(
            "These songs reached the output wrongly after other songs had played:\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // Fixes: Song skipped after a short failure of the decoder or sound output

    /**
     * The song follows another one of 24 bits, and the one after it has 16. Android opens no output
     * for a while, as when it starts its audio service again.
     */
    @Test fun aSongOf24BitsKeepsItsBitsWhenItsOutputDoesNotOpenAtOnce() {
        val before = queue.indexOfFirst { it.first.asset == "table-wav24.wav" }
        val index = queue.indexOfFirst { it.first.asset == "night-walk.flac" }
        repeatMode(Player.REPEAT_MODE_ONE)
        heard(before, "start") {
            model.play(queue.map { it.second }, before, "", shuffle = false)
        }
        // The output stays closed until the player library gives up, which is after a fifth of a
        // second, and for one more try of the song that starts again. The library counts that time
        // only while no earlier output is being released.
        val releases = AudioTrackAudioOutputProvider.Builder(app).build()
        val began = System.currentTimeMillis()
        fun givenUp() = app.debugLog.entries().any {
            it.at >= began && Fault.PLAYBACK_ERROR.text in it.text
        }
        val closedAgain = AtomicBoolean()
        val recorded = app.audioOutputs
        app.audioOutputs = { output ->
            if (!givenUp() || closedAgain.compareAndSet(false, true)) {
                output.release()
                while (releases.hasPendingReleases()) Thread.sleep(1)
                throw AudioOutputProvider.InitializationException()
            }
            recorded(output)
        }
        heard(index, "jump to $index") { model.jumpTo(index) }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        assertTrue("The player hears of the closed output", givenUp())
        assertTrue("The output was closed for the next try", closedAgain.get())
    }

    // Fixes: End of a song cut off when the next one has a different bit depth

    /**
     * A song of 16 bits and one of 24 bits use different outputs. The one that plays has to finish
     * before the other takes over, and nobody presses a button.
     */
    @Test fun songsOfDifferentDepthsRunIntoEachOtherAndKeepTheirEnds() {
        fun named(asset: String) = queue.first { it.first.asset == asset }.second
        val songs = List(3) { listOf(named("table-wav16.wav"), named("table-wav24.wav")) }.flatten()
        val ends = CopyOnWriteArrayList<KeptEnd>()
        val recorded = app.audioOutputs
        app.audioOutputs = { output -> KeptEnd(recorded(output)).also { ends += it } }
        val lagBefore = clockLag()
        val begin = System.currentTimeMillis()
        fun at(text: String) = app.debugLog.entries().firstOrNull {
            it.at >= begin && it.text.startsWith(text)
        }?.at
        compose.runOnIdle { model.play(songs, 0, "", shuffle = false) }
        // What a pause of this loop takes beyond its length, the machine stood still, and the
        // player with it.
        var stood = 0L
        while (at("queue ended") == null) {
            assertTrue("The queue never ends", System.currentTimeMillis() - begin < 60_000)
            val asleep = SystemClock.elapsedRealtime()
            Thread.sleep(250)
            stood += (SystemClock.elapsedRealtime() - asleep - 500).coerceAtLeast(0)
        }
        val played = checkNotNull(at("queue ended")) - checkNotNull(at("ready: "))
        val length = songs.size * 1_500L
        // Every song has an output of its own here, which plays until its clock says that the last
        // sound was heard, and then the next one opens within half a second.
        val lag = maxOf(lagBefore, clockLag())
        assertTrue(
            "The songs last $length ms, and they played for $played ms. The clock of the output " +
                "lies $lag ms behind.",
            played <= length + songs.size * (lag + 500) + stood
        )
        // Each end is judged at its output. The last one is released only after the test, and the
        // queue has ended only once it was heard.
        assertTrue("${ends.size} outputs for ${songs.size} songs", ends.size >= songs.size)
        assertEquals(
            "Outputs that lost the end of their song",
            emptyList<Int>(),
            ends.indices.toList().dropLast(1).filter { !ends[it].keptItsEnd }
        )
    }

    /**
     * Notes at its stop how long Android still has to play what was written into it. At its
     * release that time has to be over, and an output that is released without a stop has lost its
     * end.
     */
    private class KeptEnd(output: AudioOutput) : ForwardingAudioOutput(output) {
        private val track = checkNotNull(OutputReads.track(output))
        private var bytes = 0L
        private var stoppedAt = 0L
        private var leftMs = 0L

        @Volatile var keptItsEnd = false
            private set

        override fun write(
            buffer: ByteBuffer,
            encodedAccessUnitCount: Int,
            presentationTimeUs: Long
        ): Boolean {
            val before = buffer.position()
            val done = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
            bytes += buffer.position() - before
            return done
        }

        override fun stop() {
            val written = bytes / Util.getPcmFrameSize(track.audioFormat, track.channelCount)
            val played = OutputReads.playedFrames(track) ?: 0
            leftMs = (written - played) * 1_000 / track.sampleRate
            stoppedAt = SystemClock.elapsedRealtime()
            super.stop()
        }

        override fun release() {
            // The clock of Android is read in steps, so the end can be 150 ms short.
            keptItsEnd =
                stoppedAt > 0 && SystemClock.elapsedRealtime() - stoppedAt >= leftMs - 150
            super.release()
        }
    }

    /**
     * How many milliseconds the clock of the audio output lies behind the frames that the output
     * has played, measured without the player. On the emulators of Android 11 and 12 it falls back
     * by about 66 ms each time the output wakes, up to a second in a long run, and the player waits
     * that long at the end of an output. The clock runs only after that time has passed, so it is
     * read after two and a half seconds of silence.
     */
    private fun clockLag(): Long {
        val rate = 48_000
        val format = AudioFormat.Builder().setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        // The silence fills the buffer, because an output starts when its buffer is full.
        val silence = ShortArray(rate * 3 * 2)
        val output = AudioTrack.Builder().setAudioFormat(format)
            .setBufferSizeInBytes(silence.size * Short.SIZE_BYTES).build()
        try {
            output.write(silence, 0, silence.size)
            output.play()
            val end = SystemClock.uptimeMillis() + 10_000
            while (output.playbackHeadPosition < rate * 5 / 2) {
                assertTrue("The output plays silence", SystemClock.uptimeMillis() < end)
                Thread.sleep(10)
            }
            val clock = AudioTimestamp()
            // An output without a clock is judged by the frames that it has played.
            if (!output.getTimestamp(clock)) return 0
            val since = System.nanoTime() - clock.nanoTime
            val heard = clock.framePosition + since * rate / 1_000_000_000
            return ((output.playbackHeadPosition - heard) * 1_000 / rate).coerceAtLeast(0)
        } finally {
            output.release()
        }
    }

    // Fixes: Sound playing while paused after a change between 16-bit and 24-bit songs

    /**
     * A song of 16 bits and one of 24 bits use different outputs, and an output remembers that it
     * was told to play. The first song runs into the second one, the listener pauses and goes back
     * to the first song. Nothing may sound until Play is pressed.
     */
    @Test fun aSongOfTheOtherDepthStaysSilentWhileThePlayerIsPaused() {
        val first = queue.first { it.first.asset == "table-wav16.wav" }.second
        // Ten seconds of 24 bits, so that the pause comes long before the end of the queue.
        val file = File(app.filesDir, "sequence-long-24.wav")
        val bytes = 10 * 48_000 * 2 * 3
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
        header.putInt(16).putShort(1).putShort(2).putInt(48_000).putInt(48_000 * 6)
        header.putShort(6).putShort(24).put("data".toByteArray()).putInt(bytes)
        file.outputStream().use { it.write(header.array() + ByteArray(bytes)) }
        val second = Track(
            "local:sequence-long-24",
            "Long 24",
            "Sequence",
            "Local audio checks",
            durationMs = 10_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "test"
        ).also(app.library::save)
        val audio = app.getSystemService(android.media.AudioManager::class.java)

        // Android lists the players that are started. A paused one is not among them.
        fun sounding() = audio.activePlaybackConfigurations.any {
            it.audioAttributes.usage == android.media.AudioAttributes.USAGE_MEDIA
        }
        try {
            compose.runOnIdle { model.play(listOf(first, second), 0, "", shuffle = false) }
            // Nobody presses a button: the first song ends and the second one takes over.
            compose.waitUntil(25_000) {
                model.state.value.playback.track?.id == second.id &&
                    model.state.value.playback.playing && sounding()
            }
            compose.runOnIdle { model.togglePlay() }
            compose.waitUntil(10_000) { !model.state.value.playback.playing && !sounding() }
            compose.runOnIdle { model.previous() }
            compose.waitUntil(10_000) { model.state.value.playback.track?.id == first.id }
            // The player hands the audio of the song to its output at once. Three seconds are far
            // more than an output needs to start.
            val end = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < end) {
                assertFalse("The app shows paused", model.state.value.playback.playing)
                assertFalse("Audio plays while the app shows paused", sounding())
                Thread.sleep(100)
            }
        } finally {
            compose.runOnIdle { model.stopPlayback() }
            app.library.removeLocal(second.id)
            file.delete()
        }
    }
}
