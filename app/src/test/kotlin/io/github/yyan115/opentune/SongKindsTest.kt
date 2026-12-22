package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CodecInfo
import io.github.yyan115.opentune.playback.OutputPolicy
import java.io.File
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.shadows.ShadowMediaCodec.CodecConfig

/**
 * Every kind of song file on the player of the app: it plays to its end or stops the player with an
 * error. A song that does neither is over at once, and the listener is told nothing.
 */
@UnstableApi
class SongKindsTest : PlayerBase() {
    /** The decoders of a phone: the types that it decodes, and the ones that it only says so of. */
    private fun phone(decoded: List<String>, silent: List<String> = emptyList()) {
        val names = (decoded + silent).associateBy { "phone.$it" }
        for ((name, type) in names) {
            codecs.addCodec(
                CodecInfo(name, type),
                false,
                CodecConfig(BLOCK, BLOCK) { block, answer ->
                    if (type in decoded) answer.put(block) else block.position(block.limit())
                }
            )
        }
        h.kill()
        h.decoders = MediaCodecSelector { type, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(type, secure, tunneling).filter {
                it.name in names
            }
        }
        h.build()
    }

    @Before fun aPhoneThatDecodesEveryKind() {
        // The stand-ins for the decoders return their input, which the check of the 24-bit output
        // takes for noise. So this phone plays compressed songs with 16 bits.
        OutputPolicy.state.block("test")
        phone(SongKinds.all.mapNotNull { it.codec }.distinct())
    }

    @After fun forgetTheOutput() = OutputPolicy.state.clear()

    private fun song(kind: SongKind) = h.songs.add("kind", kind.extension, file(kind))

    private fun file(kind: SongKind) = kind.file { File("src/androidTest/assets/$it").readBytes() }

    /** What became of the song: what the outputs got of it, or the error. */
    private fun played(kind: SongKind): String {
        h.kill()
        h.build()
        h.setQueue(listOf(song(kind)))
        h.player.play()
        h.idle(3_000)
        val taken = h.float.takenBytes + h.integer.takenBytes
        val error = h.errors.singleOrNull() as PlaybackException?
        return when {
            error != null && taken == 0L -> "error ${error.errorCodeName}"
            error != null -> "error ${error.errorCodeName} after $taken bytes"
            h.player.playbackState != Player.STATE_ENDED -> "state ${h.player.playbackState}"
            taken == 0L -> "over without a sound"
            else -> "plays $taken bytes"
        }
    }

    // Fixes: Song file ending at once without a message when it cannot be played
    // Fixes the kind (table): Song file ending at once without a message when it cannot be played
    // Fixes the kind (table): Some M4A files with uncompressed audio of more than 16 bits not playing
    // Fixes the kind (table): Noise when playing some M4A files with uncompressed 8-bit audio
    @Test fun everyKindOfFilePlaysOrStopsThePlayerWithAnError() {
        val refused = "error ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED"
        val seen = SongKinds.all.associate { it.name to played(it) }
        val expected = SongKinds.all.associate { kind ->
            val size = kind.rate * SongKinds.MILLIS / 1_000 * 2L * (kind.bits ?: 0) / 8
            kind.name to when {
                kind.name == "MKA, WavPack" -> "error ERROR_CODE_PARSING_CONTAINER_MALFORMED"
                !kind.readable -> refused
                kind.codec == null -> "plays $size bytes"
                else -> seen.getValue(kind.name).takeIf { it.startsWith("plays") } ?: "plays"
            }
        }
        assertEquals(expected.entries.joinToString("\n"), seen.entries.joinToString("\n"))
    }

    @Test fun aSongThatThePhoneDoesNotDecodeStopsThePlayerWithAnError() {
        val decoded = SongKinds.all.filter { it.codec != null }
        phone(emptyList())
        assertEquals(
            decoded.associate { it.name to "error ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED" },
            decoded.associate { it.name to played(it) }
        )
    }

    /** The decoder of Android 10 for FLAC takes blocks of 32 bits and gives nothing back. */
    @Test fun aDecoderThatReturnsNothingStopsThePlayerWithAnError() {
        val decoded = SongKinds.all.filter { it.codec != null }
        phone(emptyList(), silent = decoded.mapNotNull { it.codec }.distinct())
        assertEquals(
            decoded.associate { it.name to "error ERROR_CODE_DECODING_FAILED" },
            decoded.associate { it.name to played(it) }
        )
    }

    /** A file that is cut short, or whose description has other bytes than it had. */
    private fun broken(whole: ByteArray, round: Int, random: Random): ByteArray {
        if (round % 3 == 0) return whole.copyOf(random.nextInt(whole.size))
        // The description lies at the start of most files and at the end of an M4A file.
        repeat(6) {
            val at = random.nextInt(minOf(600, whole.size))
            whole[if (round % 3 == 1) at else whole.size - 1 - at] = random.nextInt().toByte()
        }
        return whole
    }

    // Fixes the kind (generated): Playback stopping at a song file that cannot be read
    @Test fun aBrokenFileOfEveryKindPlaysOrIsSkippedAtOnce() {
        val random = Random(5)
        val skipped = listOf("skipping", "skipping to next song: 1 skipped in a row")
        var refused = 0
        for (kind in SongKinds.all.distinctBy { it.extension to it.codec }) {
            for (round in 0 until BROKEN_FILES) {
                val name = "$kind, round $round"
                h.kill()
                h.build()
                val song = h.songs.add("broken", kind.extension, broken(file(kind), round, random))
                h.setQueue(listOf(song, song(2)), positionMs = if (round % 2 == 0) 0L else LATE_MS)
                h.player.play()
                h.idle(1_000)
                if (h.errors.isEmpty()) continue
                refused++
                assertEquals(name, skipped, h.recoveries)
                assertTrue("$name: the next song plays", h.player.isPlaying)
                assertEquals(name, 1, h.player.currentMediaItemIndex)
            }
        }
        assertTrue("Only $refused files were refused", refused > 100)
    }

    @Test fun theSongBeforeOneThatCannotPlayIsHeardToItsEnd() {
        val first = song(0)
        h.setQueue(listOf(first, song(SongKinds.quickTime.first { !it.readable }), song(2)))
        h.player.play()
        h.idle(3_000)
        assertEquals("Errors while the first song plays", emptyList<Throwable>(), h.errors)
        h.idle(3_000)
        val skipped = listOf("skipping", "skipping to next song: 1 skipped in a row")
        assertEquals("The song that cannot play is skipped once", skipped, h.recoveries)
        assertEquals("The song that plays", 2, h.player.currentMediaItemIndex)
        h.idle(5_000)
        assertEquals("Errors", 1, h.errors.size)
        assertEquals(Player.STATE_ENDED, h.player.playbackState)
        val whole = h.songs.file(first.id).length() - WAV_HEADER
        assertEquals("What was heard of both songs", 2 * whole, h.integer.takenBytes)
    }

    /**
     * The compiler hands on the calls that an interface of Java asks for. A call that the interface
     * answers itself is only handed on when it is written down.
     */
    @Test fun everyCallOfThePlayerReachesTheSong() {
        val period = "androidx.media3.exoplayer.source.MediaPeriod"
        val ours = Class.forName("io.github.yyan115.opentune.playback.AudiblePeriod")
        val asked = Class.forName(period).methods.map { it.name }.toSet()
        assertTrue("Only $asked", asked.size > 10)
        assertEquals(emptySet<String>(), asked - ours.declaredMethods.map { it.name }.toSet())
    }

    private companion object {
        const val BLOCK = 100_000
        const val WAV_HEADER = 44
        const val BROKEN_FILES = 24

        /** A place close to the end of a song. */
        const val LATE_MS = 550L
    }
}
