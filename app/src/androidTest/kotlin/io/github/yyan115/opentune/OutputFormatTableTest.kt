package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OutputFormat
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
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
 * What reaches the audio output for each kind of file. A song of 16 bits or less, and every lossy
 * song, must reach it as 16-bit samples, the way that 0.7.0 sent them. Only a song of more than 16
 * bits may use float samples. A player that asked every decoder for float samples, as 0.8.0 did,
 * fails the rows of this table, and the loud and fast sound that some phones made of it can no
 * longer reach a release unnoticed.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OutputFormatTableTest {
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

    /**
     * A test recording, the decoder that it needs, the rate that the output must have and whether
     * it holds more than 16 bits.
     */
    private class Row(
        val asset: String,
        val mime: String?,
        val rate: Int,
        val highResolution: Boolean
    )

    private val rows = listOf(
        Row("music-clip.flac", "audio/flac", 44_100, false),
        Row("table-wav16.wav", null, 44_100, false),
        Row("table-aac.m4a", "audio/mp4a-latm", 44_100, false),
        Row("table-mp3.mp3", "audio/mpeg", 44_100, false),
        Row("table-opus.ogg", "audio/opus", 48_000, false),
        Row("table-flac24.flac", "audio/flac", 48_000, true),
        Row("night-walk.flac", "audio/flac", 96_000, true),
        Row("table-wav24.wav", null, 48_000, true)
    )
    private val tracks = mutableMapOf<String, Track>()

    private fun canDecode(mime: String?) = mime == null || android.media.MediaCodecList(
        android.media.MediaCodecList.REGULAR_CODECS
    ).codecInfos.any { info ->
        !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
    }

    /** The songs are in the library before the screen starts, so its first reading has them. */
    @get:Rule(order = -1)
    val songs = object : ExternalResource() {
        override fun before() = rows.forEach { row ->
            val file = File(app.filesDir, "table-${row.asset}")
            InstrumentationRegistry.getInstrumentation().context.assets.open(
                row.asset
            ).use { input -> file.outputStream().use(input::copyTo) }
            val track = Track(
                "local:table-${row.asset}",
                row.asset,
                "Format table",
                "Local audio checks",
                durationMs = 1_500,
                localUri = Uri.fromFile(file).toString(),
                quality = "test"
            )
            app.library.save(track)
            tracks[row.asset] = track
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
        compose.waitUntil(10_000) { model.state.value.local.size >= rows.size }
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        OutputPolicy.state.clear()
        tracks.values.forEach { app.library.removeLocal(it.id) }
    }

    private fun play(track: Track) {
        val opened = OutputFormat.opened
        // A song of 1.5 s is over before a late look, so it stands ten times in the queue.
        compose.runOnIdle { model.play(List(10) { track }, 0, "", shuffle = false) }
        // A song of more than 16 bits waits for the check of the guard first, so the song must be
        // heard before the output is read.
        compose.waitUntil(20_000) {
            model.state.value.playback.playing && OutputFormat.opened > opened &&
                outputs.playedMs() > 200
        }
    }

    @Test fun everyKindOfFileReachesTheOutputInTheRightFormat() {
        val failures = mutableListOf<String>()
        for (row in rows) {
            if (!canDecode(row.mime)) continue
            play(tracks.getValue(row.asset))
            val encoding = OutputFormat.encoding
            val allowed = if (row.highResolution) {
                setOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)
            } else {
                setOf(C.ENCODING_PCM_16BIT)
            }
            if (encoding !in allowed) {
                failures += "${row.asset}: the output uses encoding $encoding, allowed are $allowed"
            }
            if (outputs.encoding != encoding) {
                failures +=
                    "${row.asset}: Android opened encoding ${outputs.encoding}, not $encoding"
            }
            if (OutputFormat.sampleRate != row.rate) {
                failures +=
                    "${row.asset}: the output runs at ${OutputFormat.sampleRate} Hz and not at ${row.rate} Hz"
            }
            if (!OutputPolicy.state.floatAllowed) {
                failures +=
                    "${row.asset}: the check blocked the output of the phone: ${OutputPolicy.state.blockedReason}"
            }
            compose.runOnIdle { model.stopPlayback() }
        }
        assertTrue(
            "These files reached the output wrongly:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    /** What a row of the audio details shows. */
    private fun shown(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString("") { it.text }

    // Fixes: 64-bit floating-point files played with 16 bits
    @Test fun aFileOf64BitFloatingPointSamplesKeepsItsDepthAndTheDetailsSaySo() {
        val file = File(app.filesDir, "table-double.wav")
        val tone = SongFiles.floatWav(64, 48_000, frames = 3 * 48_000) {
            sin(it / 2 * 2 * PI * 440 / 48_000) * .2
        }
        file.writeBytes(tone)
        val song = Track(
            "local:table-double",
            "table-double.wav",
            "Format table",
            "Local audio checks",
            durationMs = 3_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "WAV · 64-bit · 48.0 kHz"
        ).also(app.library::save)
        tracks[song.title] = song
        val begin = System.currentTimeMillis()
        play(song)
        // The song stays the one that the details are about while it is paused.
        compose.runOnIdle { model.togglePlay() }
        compose.onNodeWithTag("mini-player").performClick()
        compose.onNodeWithContentDescription("Audio details").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("source-output").fetchSemanticsNodes().isNotEmpty()
        }
        val rows = listOf("source-bits", "source-decoder", "source-output").filter {
            compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            "The output of Android and the audio details",
            listOf(
                "encoding" to "${C.ENCODING_PCM_FLOAT}",
                "source-bits" to "64 bit",
                "source-decoder" to "24 bit",
                "source-output" to "24 bit (reduced from 64 bit)"
            ),
            listOf("encoding" to "${outputs.encoding}") + rows.map { it to shown(it) }
        )
        // The line is written in the background, after the output opened.
        fun logged() = app.debugLog.entries().filter {
            it.at >= begin && it.text.startsWith("output opened in ")
        }.map { it.text.substringAfter(": ") }
        compose.waitUntil(10_000) { logged().isNotEmpty() }
        assertTrue(
            "The debug log says ${logged()}",
            logged().first().startsWith("WAV 64-bit 48 kHz from local file, sent as 24-bit, mixer")
        )
        file.delete()
    }

    @Test fun aPhoneThatFailsTheCheckPlaysTheSongAt16BitsAndKeepsPlaying() {
        assumeTrue("This system has no FLAC decoder", canDecode("audio/flac"))
        val song = tracks.getValue("night-walk.flac")
        play(song)
        assertTrue(
            "A song of 24 bits starts on a float output",
            OutputFormat.encoding in
                setOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)
        )
        val opened = OutputFormat.opened
        // This is what the guard does when the buffers of a decoder do not fit.
        OutputPolicy.state.block("The test says that the output failed.")
        compose.waitUntil(20_000) {
            OutputFormat.opened > opened && outputs.playedMs() > 200 &&
                model.state.value.playback.playing &&
                model.state.value.playback.track?.id == song.id
        }
        assertEquals(
            "After the check failed the song plays at 16 bits",
            C.ENCODING_PCM_16BIT,
            OutputFormat.encoding
        )
        assertTrue(model.state.value.playback.error == null)
    }
}
