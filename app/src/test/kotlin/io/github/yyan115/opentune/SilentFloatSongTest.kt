package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.SilentPhone.Companion.FRAMES
import io.github.yyan115.opentune.SilentPhone.Companion.LOW
import io.github.yyan115.opentune.SilentPhone.Companion.OTHER
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.playback.BitPerfectReducedException
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.playback.SilentDecoderException
import java.io.File
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 24-bit songs that a decoder for float samples returns nothing for. The phone may have no float
 * samples for such a song, or the file cannot be read, so the song is tried once with 16 bits
 * before its message, and the phone keeps the 24-bit output for every other song.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SilentFloatSongTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule val folder = TemporaryFolder()
    private val phone by lazy {
        SilentPhone(ApplicationProvider.getApplicationContext<Context>(), folder)
    }

    /** How often the app was told of a mark that is kept. */
    private var kept = 0

    @Before fun aPhoneThatDecodesAlac() {
        phone.addTo(codecs)
        OutputPolicy.state.onBlocked = { kept++ }
    }

    @After fun forgetTheOutput() {
        OutputPolicy.state.clear()
        OutputPolicy.state.onBlocked = null
    }

    private fun deep(
        blocks: Int = SHORT,
        damaged: Int = 0,
        rate: Int = LOW,
        damagedFrom: Int = blocks
    ) = phone.song(blocks, damaged, rate, 24, damagedFrom)

    private fun noFloatSamples() {
        phone.knows = { float, damaged, _ -> !float && !damaged }
    }

    private fun wav() = folder.newFile().also { it.writeBytes(SongFiles.wav(16, LOW, LOW) { 0 }) }

    /** The bytes that the 16-bit output takes of so many blocks. */
    private fun sixteen(blocks: Int) = blocks * FRAMES * 4L

    private fun taken(float: Boolean) = phone.outputs[float]?.takenBytes ?: 0L

    /** A seek that comes once the song is prepared and before its decoder has answered. */
    private fun seekBeforeAnyAnswer(player: ExoPlayer, ms: Long) {
        phone.holds = true
        phone.clock.pass(500)
        player.seekTo(ms)
        phone.clock.pass(500)
        phone.holds = false
    }

    /** The app goes to the next song after a message. */
    private fun goOn(player: ExoPlayer) {
        player.seekToNextMediaItem()
        player.prepare()
        player.play()
        phone.run()
    }

    // Android 10 frees the input of a damaged block at once. On a busy phone the answer for the
    // good block was still on its way while the player handed over the rest of the song.
    // Fixes: 24-bit output switched off by a damaged or unreadable FLAC file
    @Test fun aLateAnswerForTheGoodStartOfADamagedSongLeavesThePhoneIts24Bits() {
        phone.answersLate = true
        phone.leavesOut = true
        val player = phone.start(deep(LONG, damagedFrom = 1))
        phone.run()
        assertTrue("${phone.errors}", phone.unreadable())
        assertEquals("24 bits", 1, phone.blocks(true))
        assertTrue("${OutputPolicy.state.blockedReason}", OutputPolicy.state.floatAllowed)
        assertFalse("${phone.starts}", phone.starts.any { "16-bit" in it })
        player.release()
    }

    @Test fun aSongThatCannotBeReadLeavesTheNextOneIts24Bits() {
        // How the file is damaged, and how many of its blocks are heard before that.
        val damages = listOf(
            "from its start" to 0,
            "from its third block on" to 2,
            "in its last block alone" to SHORT - 1
        )
        for (leavesOut in listOf(false, true)) {
            for ((damage, good) in damages) {
                phone.leavesOut = leavesOut
                val case = "$damage, without a block $leavesOut"
                val song = deep(damagedFrom = good)
                val player = phone.start(song, deep(MIDDLE))
                phone.run()
                if (good == 0) {
                    assertTrue("$case: ${phone.errors}", phone.unreadable())
                    assertEquals(case, listOf(0), phone.failedAt)
                    goOn(player)
                }
                assertEquals(case, if (good == 0) 1 else 0, phone.errors.size)
                assertEquals("$case: 24 bits", good + MIDDLE, phone.blocks(true))
                assertEquals("$case: 16 bits", 0, phone.blocks(false))
                assertTrue("$case: the mark", OutputPolicy.state.floatAllowed)
                player.release()
            }
        }
    }

    /** Chance decides which songs follow each other, how late and with what a decoder answers. */
    @Test fun goodSongsPlayWholeHoweverTheirDecoderAnswers() {
        repeat(QUEUES) { number ->
            val random = Random(number)
            val songs = List(random.nextInt(1, 4)) {
                val rate = if (random.nextBoolean()) LOW else OTHER
                val bits = if (random.nextBoolean()) 24 else 16
                Triple(random.nextInt(1, MOST), rate, bits)
            }
            phone.chance = random
            val files = songs.map { (blocks, rate, bits) -> phone.song(blocks, 0, rate, bits) }
            phone.playToTheEnd(*files.toTypedArray())
            val queue = "Queue $number: $songs"
            fun blocksOf(depth: Int) = songs.filter { it.third == depth }.sumOf { it.first }
            assertEquals(queue, emptyList<Any>(), phone.errors)
            assertEquals(queue, blocksOf(24), phone.blocks(true))
            assertEquals(queue, blocksOf(16), phone.blocks(false))
            assertTrue(queue, OutputPolicy.state.floatAllowed)
        }
    }

    @Test fun aPhoneWithoutFloatSamplesPlaysEvery24BitSongWholeAt16Bits() {
        noFloatSamples()
        for (leavesOut in listOf(false, true)) {
            for (blocks in listOf(SHORT, TEN_SECONDS, LONG)) {
                val queues = mapOf<String, () -> Pair<List<File>, Long>>(
                    "alone" to { listOf(deep(blocks)) to sixteen(blocks) },
                    "before one of its format" to {
                        listOf(deep(blocks), deep()) to sixteen(blocks + SHORT)
                    },
                    "before one of another format" to {
                        listOf(deep(blocks), deep(rate = OTHER)) to sixteen(blocks + SHORT)
                    },
                    "before a file without a decoder" to {
                        listOf(deep(blocks), wav()) to sixteen(blocks) + LOW * 4L
                    },
                    "behind a 16-bit song" to {
                        listOf(phone.song(SHORT), deep(blocks)) to sixteen(SHORT + blocks)
                    }
                )
                for ((queue, made) in queues) {
                    phone.leavesOut = leavesOut
                    val case = "$queue, $blocks blocks, without a block $leavesOut"
                    val (songs, bytes) = made()
                    phone.playToTheEnd(*songs.toTypedArray())
                    assertEquals(case, emptyList<Any>(), phone.errors)
                    assertEquals(case, bytes, taken(false))
                    assertEquals(case, 0L, taken(true))
                    assertFalse("$case: the mark", OutputPolicy.state.floatAllowed)
                    assertEquals("$case: a mark that is kept", 0, kept)
                }
            }
        }
    }

    @Test fun aDecoderWithoutFloatSamplesForOneSongPlaysItAt16Bits() {
        phone.knows = { float, damaged, rate -> !damaged && !(float && rate == OTHER) }
        phone.playToTheEnd(deep(), deep(rate = OTHER), deep())
        assertEquals(emptyList<Any>(), phone.errors)
        assertEquals("The first song", SHORT, phone.blocks(true))
        assertEquals("That song and the one after it", 2 * SHORT, phone.blocks(false))
    }

    /**
     * The listener seeks while the decoder has not answered yet. What is heard after it on a phone
     * without float samples is what a phone with them gives.
     */
    @Test fun aSongThatIsTriedAgainIsHeardFromItsPlace() {
        val queues = mapOf<String, () -> List<File>>(
            "alone" to { listOf(deep(MIDDLE)) },
            "before one of its format" to { listOf(deep(MIDDLE), deep()) },
            "before one of another format" to { listOf(deep(MIDDLE), deep(rate = OTHER)) }
        )
        for ((queue, songs) in queues) {
            val heard = listOf(true, false).map { floatSamples ->
                if (floatSamples) phone.knows = { _, damaged, _ -> !damaged } else noFloatSamples()
                val player = phone.start(*songs().toTypedArray())
                seekBeforeAnyAnswer(player, SEEK_MS)
                phone.run()
                assertEquals(queue, emptyList<Any>(), phone.errors)
                player.release()
                phone.times.getValue(floatSamples).toList()
            }
            assertEquals(queue, heard[0], heard[1])
        }
    }

    @Test fun aSeekIntoTheLastBlockSaysNothingAndTakesNoBits() {
        val cases = mapOf<String, () -> File>(
            "a float decoder that needs two blocks" to {
                phone.needsTwoBlocks = { float -> float }
                deep(MIDDLE)
            },
            "decoders that need two blocks" to {
                phone.needsTwoBlocks = { true }
                deep(MIDDLE)
            },
            "a damaged last block" to {
                phone.needsTwoBlocks = { false }
                deep(MIDDLE, damagedFrom = MIDDLE - 1)
            }
        )
        for ((case, song) in cases) {
            // Alone, and before a song, which the player reads before the end of the first one.
            for (next in listOf(0, LONG)) {
                val songs = listOfNotNull(song(), deep(next).takeIf { next > 0 })
                val player = phone.start(*songs.toTypedArray())
                seekBeforeAnyAnswer(player, IN_THE_LAST_BLOCK_MS)
                phone.run()
                val what = "$case, $next blocks after it: ${phone.starts}"
                assertEquals(what, emptyList<Any>(), phone.errors)
                assertEquals(what, Player.STATE_ENDED, player.playbackState)
                assertEquals(what, next, phone.blocks(true))
                assertTrue(what, OutputPolicy.state.floatAllowed)
                assertFalse(what, phone.starts.any { it.endsWith("16-bit") })
                player.release()
            }
        }
    }

    /**
     * The recovery of the player takes it back to the start of a song whose next one it has read,
     * so what the second decoder gets before the place of the listener counts for nothing.
     */
    @Test fun aPlaceFarIntoASongThatIsTriedAgainIsKept() {
        noFloatSamples()
        val player = phone.start(deep(FAR), deep())
        seekBeforeAnyAnswer(player, FAR_MS)
        phone.run()
        assertEquals(emptyList<Any>(), phone.errors)
        // The blocks from the one that holds the place of the listener on, and the next song.
        val blocks = phone.times.getValue(false).size
        assertEquals("${phone.times}", FAR - FAR_MS.toInt() / 512 - 1 + SHORT, blocks)
        player.release()
    }

    @Test fun aDamagedEndThatIsTriedAgainHasItsMessage() {
        val player = phone.start(deep(MIDDLE, damagedFrom = MIDDLE / 2), deep())
        seekBeforeAnyAnswer(player, IN_THE_DAMAGED_HALF_MS)
        phone.run()
        assertTrue("${phone.errors}", phone.unreadable())
        assertEquals(listOf(0), phone.failedAt)
        assertTrue(OutputPolicy.state.floatAllowed)
        player.release()
    }

    @Test fun aSongThatWasHeardWithFloatSamplesIsNotTriedAgain() {
        val player = phone.start(deep(LONG, damagedFrom = MIDDLE))
        phone.run(1_000)
        player.seekTo(DAMAGED_END_MS)
        phone.run()
        assertTrue("${phone.errors}", phone.unreadable())
        assertEquals(listOf("$LOW float"), phone.starts)
        player.release()
    }

    @Test fun aSongWithItsMessageIsAskedForFloatSamplesAgainTheNextTime() {
        val player = phone.start(deep(damaged = SHORT))
        phone.run()
        player.seekTo(0)
        player.prepare()
        player.play()
        phone.run()
        assertEquals(2, phone.errors.size)
        val twice = listOf("$LOW float", "$LOW 16-bit")
        assertEquals(twice + twice, phone.starts)
        player.release()
    }

    /** The decoder of the second try has the same format as the next song, and is not kept. */
    @Test fun aSkipDuringTheSecondTryLeavesTheNextSongIts24Bits() {
        val player = phone.start(deep(damaged = SHORT), deep(MIDDLE))
        phone.clock.until("the second try") { phone.starts.size == 2 }
        phone.holds = true
        player.seekToNextMediaItem()
        phone.clock.handled()
        phone.holds = false
        phone.run()
        assertEquals(emptyList<Any>(), phone.errors)
        assertEquals("${phone.starts}", MIDDLE, phone.blocks(true))
        assertEquals(0, phone.blocks(false))
        assertTrue(OutputPolicy.state.floatAllowed)
        player.release()
    }

    /** A file without a decoder has no part in a second try, so its sound says nothing of it. */
    @Test fun aSkipToAFileWithoutADecoderDuringTheSecondTryLeavesThePhoneIts24Bits() {
        val player = phone.start(deep(damaged = SHORT), wav(), deep(MIDDLE))
        phone.slowToTake = true
        phone.clock.until("the second try") { phone.starts.size == 2 }
        player.seekToNextMediaItem()
        phone.clock.handled()
        phone.slowToTake = false
        phone.run()
        assertEquals(emptyList<Any>(), phone.errors)
        assertTrue("${OutputPolicy.state.blockedReason}", OutputPolicy.state.floatAllowed)
        assertEquals("${phone.starts}", MIDDLE, phone.blocks(true))
        player.release()
    }

    /**
     * The song is damaged from its middle on, and the listener seeks back before the second try has
     * returned anything. What is heard then says nothing about float samples.
     */
    @Test fun aSeekBackDuringTheSecondTryLeavesThePhoneIts24Bits() {
        val player = phone.start(deep(MIDDLE, damagedFrom = MIDDLE / 2), deep())
        seekBeforeAnyAnswer(player, IN_THE_DAMAGED_HALF_MS)
        phone.clock.until("the second try") { phone.starts.size == 2 }
        phone.holds = true
        // Not to the very start, where the recovery has put the player already.
        player.seekTo(0, 500)
        phone.clock.handled()
        phone.holds = false
        phone.run()
        assertEquals(emptyList<Any>(), phone.errors)
        assertTrue("${phone.starts}", OutputPolicy.state.floatAllowed)
        player.release()
    }

    @Test fun theLogNamesAPhoneWithoutFloatSamplesAndNoDamagedSong() {
        phone.playToTheEnd(deep(damaged = SHORT))
        assertEquals(emptyList<String?>(), phone.failures.map { it.message })
        noFloatSamples()
        phone.playToTheEnd(deep(), deep())
        assertEquals(
            listOf("The decoder returned no float samples"),
            phone.failures.map { it.message }
        )
    }

    /** A bit-perfect connection takes no song with fewer bits than it has. */
    @Test fun aBitPerfectConnectionGivesEachSongItsOwnMessage() {
        phone.refuses = true
        phone.playToTheEnd(deep(damaged = SHORT))
        assertTrue("${phone.errors}", phone.unreadable())
        noFloatSamples()
        val player = phone.start(deep())
        phone.run()
        assertTrue(
            "${phone.errors}",
            phone.errors.single().causes.any { it is BitPerfectReducedException }
        )
        assertEquals(0L, taken(false))
        player.release()
    }

    private companion object {
        /** The blocks of a song of 1.5, of 10.2 and of 12 seconds, and of one of 6. */
        const val SHORT = 3
        const val QUEUES = 60

        /** A file of 24 bits of so many blocks is still loaded in one piece. */
        const val MOST = 28
        const val MIDDLE = 12
        const val TEN_SECONDS = 20
        const val LONG = 24
        const val FAR = 40

        /** A place of a song of [FAR] blocks, more than ten seconds after its start. */
        const val FAR_MS = 18_000L

        /** Places of a song of [MIDDLE] blocks, of which each holds 512 ms. */
        const val SEEK_MS = 3_000L
        const val IN_THE_LAST_BLOCK_MS = 6_100L
        const val IN_THE_DAMAGED_HALF_MS = 4_000L

        /** A place in the damaged half of a song of [LONG] blocks, long before its end. */
        const val DAMAGED_END_MS = 8_000L
    }
}
