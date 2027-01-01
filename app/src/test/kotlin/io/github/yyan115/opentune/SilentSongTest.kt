package io.github.yyan115.opentune

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.util.ReleasableExecutor
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CodecInfo
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.SilentPhone.Companion.FRAMES
import io.github.yyan115.opentune.SilentPhone.Companion.LOW
import io.github.yyan115.opentune.SilentPhone.Companion.OTHER
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.playback.BitPerfectReducedException
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.OpenTuneRenderers
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.playback.SilentDecoderException
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowMediaCodec.CodecConfig

/**
 * Songs that a decoder returns nothing for, on the player of the app: each one ends with its
 * message, also when other songs follow it, and no good song is taken for one. The songs have 16
 * bits, whose decoder is judged by its silence alone.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SilentSongTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule val folder = TemporaryFolder()
    private val phone by lazy {
        SilentPhone(ApplicationProvider.getApplicationContext<Context>(), folder)
    }

    @Before fun aPhoneThatDecodesAlac() = phone.addTo(codecs)

    @After fun forgetTheOutput() = OutputPolicy.state.clear()

    /** A WAV file of one second, which needs no decoder. */
    private fun wav() = folder.newFile().also { it.writeBytes(SongFiles.wav(16, LOW, LOW) { 0 }) }

    // Fixes: No message for a FLAC song without sound when another song follows it
    // Fixes the kind (table): No message for a FLAC song without sound when another song follows it
    @Test fun aSilentSongThatOthersFollowHasItsMessage() {
        val followers = listOf(
            "another format" to phone.song(SHORT, rate = OTHER),
            "a file without a decoder" to wav()
        )
        for ((case, next) in followers) {
            val player = phone.start(phone.song(SHORT, damaged = SHORT), next)
            phone.run()
            assertTrue("$case: ${phone.errors}", phone.unreadable())
            assertEquals(case, listOf(0), phone.failedAt)
            assertEquals("$case waits", 0L, phone.outputs[false]?.takenBytes ?: 0L)
            // The recovery of the app goes to the next one.
            player.seekTo(1, 0)
            player.prepare()
            player.play()
            phone.run()
            assertTrue("$case is heard", phone.outputs.getValue(false).takenBytes > 0)
            assertEquals(case, 1, phone.errors.size)
            player.release()
        }
    }

    /**
     * A silent song of a little more than ten seconds is not judged by the audio that its decoder
     * gets, and the next song of its format is read once the player is near its end.
     */
    @Test fun aSilentSongOfTenSecondsThatOthersFollowHasItsMessage() {
        val player = phone.start(phone.song(TEN_SECONDS, damaged = TEN_SECONDS), phone.song(SHORT))
        phone.run()
        assertTrue("${phone.errors}", phone.unreadable())
        assertEquals(listOf(0), phone.failedAt)
        assertEquals("The next song waits", 0, phone.blocks(false))
        player.release()
    }

    @Test fun aSilentSongBehindAWavFileIsHeardOfOnce() {
        phone.playToTheEnd(wav(), phone.song(SHORT, damaged = SHORT), wav())
        assertTrue("${phone.errors}", phone.unreadable())
        assertEquals(listOf(1), phone.failedAt)
    }

    // Fixes: 24-bit output switched off by a damaged or unreadable FLAC file
    @Test fun aDamaged24BitSongLeavesTheNextOneIts24Bits() {
        val damaged = phone.song(SHORT, damaged = SHORT, bits = 24)
        val player = phone.start(damaged, phone.song(SHORT, bits = 24))
        phone.run()
        assertTrue("${phone.errors}", phone.unreadable())
        // The recovery of the app goes to the next one.
        player.seekTo(1, 0)
        player.prepare()
        player.play()
        phone.run()
        assertEquals(SHORT, phone.blocks(true))
        assertTrue("${OutputPolicy.state.blockedReason}", OutputPolicy.state.floatAllowed)
        player.release()
    }

    // Fixes: Silence and a pause at a song file that is damaged after its start
    // Fixes the kind (table): Silence and a pause at a song file that is damaged after its start
    @Test fun aSongThatIsDamagedLongBeforeItsEndHasItsMessage() {
        // The blocks that are good, of 24 blocks of half a second, and whether the rest is missed.
        for ((good, unreadable) in listOf(1 to true, 3 to true, LONG - 10 to false)) {
            for (leavesOut in listOf(false, true)) {
                for (bits in listOf(16, 24)) {
                    phone.leavesOut = leavesOut
                    val case = "$bits bits, $good good blocks, without a block $leavesOut"
                    val damaged = phone.song(LONG, bits = bits, damagedFrom = good)
                    val player = phone.start(damaged, phone.song(SHORT))
                    phone.run()
                    assertEquals("$case: ${phone.errors}", unreadable, phone.errors.isNotEmpty())
                    if (unreadable) {
                        assertTrue("$case: ${phone.errors}", phone.unreadable())
                        assertEquals(case, listOf(0), phone.failedAt)
                    }
                    player.release()
                }
            }
        }
    }

    @Test fun aSilentSongBehindAGoodOneHasItsMessage() {
        phone.playToTheEnd(phone.song(SHORT), phone.song(SHORT, damaged = SHORT))
        assertTrue("${phone.errors}", phone.unreadable())
        assertEquals(listOf(1), phone.failedAt)
        assertEquals(SHORT, phone.blocks(false))
    }

    /**
     * The player fills every input of a decoder before it asks for an answer. With blocks of more
     * than a second, those of one round hold more than ten seconds.
     */
    @Test fun aGoodSongWithBlocksOfMoreThanASecondPlaysWhole() {
        phone.playToTheEnd(phone.song(LONG_BLOCKS, rate = SLOW))
        assertEquals(emptyList<Any>(), phone.errors)
        assertEquals(LONG_BLOCKS, phone.blocks(false))
    }

    /**
     * The player library leaves such a block out and flushes the decoder, which may not have had a
     * chance to answer for the blocks before it.
     */
    @Test fun aBlockThatIsTooLargeForTheDecoderLeavesTheSongPlaying() {
        phone.smallInput = 3
        phone.playToTheEnd(phone.song(LONG))
        assertEquals(emptyList<Any>(), phone.errors)
        // The flush takes the two blocks before the large one with it.
        assertEquals("The blocks after the large one", LONG - 3, phone.blocks(false))
        assertEquals(
            listOf("InsufficientCapacityException"),
            phone.failures.map { it.javaClass.simpleName }
        )
    }

    @Test fun aSeekOrASkipBeforeTheFirstAnswerSaysNothing() {
        for (skip in listOf(false, true)) {
            val player = phone.start(phone.song(MIDDLE), phone.song(SHORT, rate = OTHER))
            // The decoder holds the first blocks, as long as this test lets it.
            phone.holds = true
            player.seekTo(0, 0)
            phone.clock.pass(500)
            if (skip) player.seekToNextMediaItem() else player.seekTo(2_000)
            phone.clock.handled()
            phone.holds = false
            phone.run()
            assertEquals("Skip $skip", emptyList<Any>(), phone.errors)
            player.release()
        }
    }

    /**
     * The player goes on by its clock through a silent song while the next one still loads. An
     * error that is told then would count for the song that the player is at.
     */
    @Test fun aSongThatLoadsLateIsNotTakenForTheOneThatCannotBeRead() {
        val length = SHORT * FRAMES * 1_000L / LOW
        val ends = (0L..100L step 5).map { left ->
            val queue = arrayOf(
                phone.song(SHORT),
                phone.song(SHORT, damaged = SHORT),
                phone.song(SHORT)
            )
            val loads = LateLoads()
            val player = phone.start(*queue, loads = loads)
            phone.clock.until("the silent song is nearly over") {
                (player.currentMediaItemIndex == 1 && player.currentPosition >= length - left) ||
                    player.playbackState == Player.STATE_IDLE
            }
            // The songs load on the thread of the player.
            phone.clock.fake.createHandler(player.playbackLooper, null).post {
                while (loads.waiting.isNotEmpty()) loads.waiting.removeFirst().run()
            }
            // In short steps, so that the player reads the next song before its clock is past.
            val soon = phone.clock.fake.elapsedRealtime() + 300
            phone.clock.until("the next song is read") {
                phone.clock.fake.elapsedRealtime() >= soon
            }
            phone.run(10_000)
            val at = phone.failedAt.singleOrNull() ?: NOWHERE
            val heard = if (at == 1) SHORT else 2 * SHORT
            assertEquals("$left ms before the end, error at $at", heard, phone.blocks(false))
            player.release()
            at
        }
        assertEquals("Both ways are seen: $ends", setOf(1, NOWHERE), ends.toSet())
    }

    /** The loads of the songs. The ones after the first two wait until the test runs them. */
    private class LateLoads : ReleasableExecutor {
        private var early = 2
        val waiting = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            if (early-- > 0) command.run() else waiting += command
        }

        override fun release() = Unit
    }

    private companion object {
        const val NOWHERE = -1

        /** A rate at which a block of ALAC holds 1.37 seconds. */
        const val SLOW = 3_000
        const val LONG_BLOCKS = 16

        /**
         * The blocks of a song of 12 seconds, of one of 10.2 seconds, of one of 6 seconds, and of
         * one that ends in the second second.
         */
        const val LONG = 24
        const val TEN_SECONDS = 20
        const val MIDDLE = 12
        const val SHORT = 3
    }
}

/**
 * The player of the app, on a clock that the test moves, on a phone whose decoder of ALAC the test
 * plays. The decoder gives the samples of each block that it knows, in the size that it was asked
 * for, and an empty block for each other one, as Android does. The songs have the blocks of ALAC,
 * each of [FRAMES] samples.
 */
@UnstableApi
internal class SilentPhone(private val context: Context, private val folder: TemporaryFolder) {
    /** Whether a decoder for float samples, or 16 bits, knows a block of a song of this rate. */
    var knows: (float: Boolean, damaged: Boolean, rate: Int) -> Boolean =
        { _, damaged, _ -> !damaged }

    /** A decoder for which this holds brings nothing for a block that it got alone. */
    var needsTwoBlocks: (float: Boolean) -> Boolean = { false }

    /** Gives, by chance, late answers and empty blocks before those of a good song. */
    var chance: Random? = null

    /** Whether a bit-perfect connection turns down every stream that reduces its song. */
    var refuses = false

    /** The times of the blocks that reached the output for float samples, or for 16 bits. */
    val times = mutableMapOf<Boolean, MutableList<Long>>()

    /** Whether a block that the decoder does not know brings no block at all. */
    var leavesOut = false

    /** Whether the decoder keeps every answer back. */
    var holds = false

    /** Whether a decoder for float samples answers late while it takes audio fast, see [late]. */
    var answersLate = false

    /** Whether a decoder for 16 bits takes no audio yet, as a slow one right after its start. */
    var slowToTake = false

    /** The input, counted from one, that is too small for its block, or none. */
    var smallInput = 0

    var clock = PlayerClock()
    val starts = mutableListOf<String>()
    val errors = mutableListOf<PlaybackException>()

    /** The place in the queue at each error, and when the last one came. */
    val failedAt = mutableListOf<Int>()
    var errorAfterMs = 0L
    val failures = mutableListOf<Exception>()
    var open = 0
    var most = 0

    /** The output for float samples, and the one for 16 bits. */
    val outputs = mutableMapOf<Boolean, RecordingSink>()
    private var inputsTaken = 0

    fun addTo(codecs: ShadowMediaCodecConfig) = codecs.addCodec(
        CodecInfo(DECODER, "audio/alac"),
        false,
        CodecConfig(BUFFER, BUFFER) { block, result -> result.put(block) }
    )

    private fun decoder(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val format = configuration.mediaFormat
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val float = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
        starts += "$rate ${if (float) "float" else "16-bit"}"
        most = maxOf(most, ++open)
        val real = DefaultMediaCodecAdapterFactory(context).forceDisableAsynchronous()
            .createAdapter(configuration)
        val inputs = mutableMapOf<Int, ByteBuffer>()
        val damagedAt = mutableMapOf<Long, Boolean>()
        var blocks = 0
        val standIn = Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader,
            arrayOf(MediaCodecAdapter::class.java)
        ) { _, method, arguments ->
            if ((method.name == "dequeueOutputBufferIndex" && holds) ||
                (method.name == "dequeueInputBufferIndex" && slowToTake && !float)
            ) {
                return@newProxyInstance MediaCodec.INFO_TRY_AGAIN_LATER
            }
            if (method.name == "queueInputBuffer" && arguments[2] as Int > 0) {
                damagedAt[arguments[3] as Long] = isDamaged(inputs.getValue(arguments[0] as Int))
                blocks++
            }
            if (method.name == "flush") blocks = 0
            val result = try {
                method.invoke(real, *arguments.orEmpty())
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
            when (method.name) {
                "getInputBuffer" -> if (++inputsTaken == smallInput) {
                    ByteBuffer.allocate(SMALL)
                } else {
                    result.also { inputs[arguments[0] as Int] = it as ByteBuffer }
                }

                "dequeueOutputBufferIndex" -> {
                    val info = arguments[0] as MediaCodec.BufferInfo
                    var index = result as Int
                    while (index >= 0 && info.size > 0) {
                        val damaged = damagedAt.getValue(info.presentationTimeUs)
                        val alone = blocks == 1 && needsTwoBlocks(float)
                        val known = !alone && knows(float, damaged, rate)
                        if (known || !leavesOut) {
                            val size = if (known) FRAMES * 2 * if (float) 4 else 2 else 0
                            info.set(0, size, info.presentationTimeUs, info.flags)
                            break
                        }
                        real.releaseOutputBuffer(index, false)
                        index = real.dequeueOutputBufferIndex(info)
                    }
                    index
                }

                "getOutputBuffer" -> ByteBuffer.allocateDirect(BUFFER)

                "getOutputFormat" -> MediaFormat.createAudioFormat("audio/raw", rate, 2).apply {
                    if (float) setInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_FLOAT)
                }

                "release" -> result.also { open-- }

                else -> result
            }
        } as MediaCodecAdapter
        val decoder = if (float && answersLate) late(standIn) else standIn
        return chance?.let { byChance(decoder, it) } ?: decoder
    }

    /**
     * A decoder that takes the answers of [decoder] as they are made, so that their inputs are free
     * again, as one that drops the blocks that it cannot read. The player gets [FIRST_BLOCKS]
     * blocks in at first, then as many as it likes, and the first answer when it asks the third
     * time.
     */
    private fun late(decoder: MediaCodecAdapter): MediaCodecAdapter {
        val made = ArrayDeque<Pair<Int, MediaCodec.BufferInfo>>()
        var format = false
        var blocks = 0
        var asked = 0

        fun take() {
            while (true) {
                val info = MediaCodec.BufferInfo()
                val index = decoder.dequeueOutputBufferIndex(info)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = true
                    index < 0 -> return
                    else -> made.addLast(index to info)
                }
            }
        }

        fun answer(info: MediaCodec.BufferInfo): Int {
            if (asked < LOOKS_BEFORE_AN_ANSWER) {
                asked++
                return MediaCodec.INFO_TRY_AGAIN_LATER
            }
            if (format) {
                format = false
                return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
            }
            val (index, held) = made.removeFirstOrNull()
                ?: return MediaCodec.INFO_TRY_AGAIN_LATER
            info.set(held.offset, held.size, held.presentationTimeUs, held.flags)
            return index
        }

        return Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader,
            arrayOf(MediaCodecAdapter::class.java)
        ) { _, method, arguments ->
            fun passed() = try {
                method.invoke(decoder, *arguments.orEmpty())
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
            when (method.name) {
                "dequeueOutputBufferIndex" -> answer(arguments[0] as MediaCodec.BufferInfo)

                "dequeueInputBufferIndex" ->
                    if (asked < LOOKS_BEFORE_AN_ANSWER &&
                        blocks >= FIRST_BLOCKS
                    ) {
                        MediaCodec.INFO_TRY_AGAIN_LATER
                    } else {
                        passed()
                    }

                "queueInputBuffer" -> passed().also {
                    blocks++
                    take()
                }

                else -> passed()
            }
        } as MediaCodecAdapter
    }

    /** A decoder that answers late now and then, and puts empty blocks before some answers. */
    private fun byChance(decoder: MediaCodecAdapter, chance: Random): MediaCodecAdapter {
        // The answer that an empty block came before, and the index of that block.
        var after: Pair<Int, MediaCodec.BufferInfo>? = null
        var empty = -1
        return Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader,
            arrayOf(MediaCodecAdapter::class.java)
        ) { _, method, arguments ->
            fun passed() = try {
                method.invoke(decoder, *arguments.orEmpty())
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
            when (method.name) {
                "dequeueOutputBufferIndex" -> {
                    val info = arguments[0] as MediaCodec.BufferInfo
                    val kept = after
                    if (kept != null) {
                        // Right behind the empty one. The player takes a decoder that stays behind
                        // the last block of a stream for a long time to be done with it.
                        after = null
                        val (index, held) = kept
                        info.set(held.offset, held.size, held.presentationTimeUs, held.flags)
                        index
                    } else if (chance.nextInt(3) == 0) {
                        MediaCodec.INFO_TRY_AGAIN_LATER
                    } else {
                        val index = passed() as Int
                        if (index >= 0 && info.size > 0 && chance.nextInt(4) == 0) {
                            val held = MediaCodec.BufferInfo()
                            held.set(info.offset, info.size, info.presentationTimeUs, info.flags)
                            after = index to held
                            empty = index
                            info.set(0, 0, info.presentationTimeUs, 0)
                        }
                        index
                    }
                }

                "releaseOutputBuffer" -> if (arguments[0] == empty) {
                    empty = -1
                    null
                } else {
                    passed()
                }

                "flush" -> {
                    after = null
                    passed()
                }

                else -> passed()
            }
        } as MediaCodecAdapter
    }

    /** The blocks of a damaged song are told from those of a good one by their samples. */
    private fun isDamaged(block: ByteBuffer) = block.get(MARK) != 0.toByte()

    /** A song whose first [damaged] blocks, and those from [damagedFrom] on, cannot be read. */
    fun song(
        blocks: Int,
        damaged: Int = 0,
        rate: Int = LOW,
        bits: Int = 16,
        damagedFrom: Int = blocks
    ): File {
        // Two samples of each frame, one for each channel.
        val sample = { index: Int ->
            val block = index / (FRAMES * 2)
            if (block < damaged || block >= damagedFrom) 1.0 / 3 else 0.0
        }
        val (info, packets) = SongContainers.alac(bits, rate, blocks * FRAMES, sample)
        val entry = Mp4Boxes.soundEntry("alac", 2, bits, rate, Mp4Boxes.full("alac", 0, info))
        return folder.newFile().also {
            it.writeBytes(SongContainers.mp4("M4A ", entry, rate, packets))
        }
    }

    /** Starts to play the songs one after the other, on a phone that was not asked about yet. */
    fun start(vararg songs: File, loads: ReleasableExecutor? = null): ExoPlayer {
        OutputPolicy.state.clear()
        listOf(starts, errors, failedAt, failures, outputs.keys, times.keys).forEach { it.clear() }
        open = 0
        most = 0
        holds = false
        slowToTake = false
        inputsTaken = 0
        clock = PlayerClock()
        val renderers = OpenTuneRenderers(
            context,
            { _, float, _ ->
                val sink = RecordingSink("$float", clock.fake) { 0 }.also { outputs[float] = it }
                SkipsEmpty(sink, times.getOrPut(float) { mutableListOf() })
            },
            refuse = { bits, _ ->
                BitPerfectReducedException(Dac(3, "DAC"), "$bits-bit", 16).takeIf { refuses }
            },
            adapters = { MediaCodecAdapter.Factory(::decoder) }
        )
        renderers.setMediaCodecSelector { type, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(type, secure, tunneling)
                .filter { it.name == DECODER }
        }
        val sources = if (loads == null) {
            clock.sources(context)
        } else {
            DefaultMediaSourceFactory(context).setDownloadExecutor { loads }
        }
        val player = buildOpenTunePlayer(context, renderers, sources, clock.fake)
        val begin = clock.fake.elapsedRealtime()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errors += error
                failedAt += player.currentMediaItemIndex
                errorAfterMs = clock.fake.elapsedRealtime() - begin
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioCodecError(time: AnalyticsListener.EventTime, error: Exception) {
                failures += error
            }
        })
        clock.load(player, songs.first())
        player.addMediaItems(songs.drop(1).map { MediaItem.fromUri(Uri.fromFile(it)) })
        player.play()
        return player
    }

    /** Lets the player work. */
    fun run(ms: Long = 60_000) = repeat((ms / STEP_MS).toInt()) { clock.pass(STEP_MS) }

    /** Plays the songs to the end of the queue, or to an error. */
    fun playToTheEnd(vararg songs: File) {
        val player = start(*songs)
        run()
        val end = if (errors.isEmpty()) Player.STATE_ENDED else Player.STATE_IDLE
        assertEquals("The player at the end, after $starts", end, player.playbackState)
        player.release()
    }

    /** The blocks that reached an output, the one for float samples or the one for 16 bits. */
    fun blocks(float: Boolean): Int {
        val frame = if (float) 8 else 4
        return ((outputs[float]?.takenBytes ?: 0) / frame / FRAMES).toInt()
    }

    /** Whether the one error of the player says that the decoder returned nothing. */
    fun unreadable() = errors.single().causes.any { it is SilentDecoderException }

    /**
     * The outputs of the player library take an empty buffer and do nothing with it, and one that
     * never got a buffer counts as ended.
     */
    private class SkipsEmpty(sink: AudioSink, private val times: MutableList<Long>) :
        ForwardingAudioSink(sink) {
        private var got = false

        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int
        ): Boolean {
            got = true
            if (!buffer.hasRemaining()) return true
            val took = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            if (took) times += presentationTimeUs
            return took
        }

        override fun isEnded() = !got || super.isEnded()

        override fun flush() = super.flush().also { got = false }
    }

    companion object {
        const val DECODER = "phone.alac"
        const val FRAMES = 4_096
        const val LOW = 8_000
        const val OTHER = 11_025
        const val STEP_MS = 100L

        private const val FIRST_BLOCKS = 4
        private const val LOOKS_BEFORE_AN_ANSWER = 2
        private const val BUFFER = 100_000
        private const val SMALL = 16

        /** A byte of a block that holds a sample of a damaged song, and zero of a good one. */
        private const val MARK = 20
    }
}
