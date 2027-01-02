package io.github.yyan115.opentune

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.Mp4Fragments
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every kind of song of TIDAL and of the listener, in every way that the player gets it, sought
 * with the seek bar of the player. What Android gets after the seek is compared sample by sample
 * with the song. The samples of a FLAC song are known. A song of AAC is held to what the decoder
 * of the phone makes of the same samples of the file.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SeekInEveryKindTest {
    @get:Rule(order = -5)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val downloads = EmptyDownloadQueue()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val outputs = CopyOnWriteArrayList<RecordedOutput>()
    private val streams = mutableMapOf<String, (String) -> String>()
    private val files = mutableListOf<File>()

    /** What the decoder of the phone makes of a whole file, by the size of the file. */
    private val wholes = mutableMapOf<Int, Sound>()

    /** The places in ms that the player was sent to, in order. */
    private val moves = CopyOnWriteArrayList<Long>()
    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) moves += newPosition.positionMs
        }
    }

    private enum class Kind(
        val codec: String,
        val bits: Int,
        val rate: Int,
        val asset: String?,
        val quality: AudioQuality,
        /**
         * The samples at the start of the output after a seek that are not compared. A decoder of
         * AAC can lay the end of the block that it had before the seek over its first block, which
         * Android 13 does at times. The decoder of HE-AAC also builds its high tones from the last
         * block before the seek. Only a range is known for that one, see [lastBefore], and another
         * one of the range is heard for up to 0.6 s.
         */
        val started: Int = 0,
        /** The sound after a seek in ms that is taken for the comparison. */
        val listened: Long = 300,
        /**
         * How far a sample may be off, in the steps of 16 bits. After the samples that are not
         * compared, most of the blocks that the decoder of HE-AAC can have had last before the seek
         * change what it returns by up to 3 steps, for as long as 1.5 s on Android 11 and 13. The
         * one in which the song stops changes it by more than 1,000.
         */
        val off: Int = 0
    ) {
        AAC_LOW("mp4a.40.5", 16, 44_100, FragmentedSongs.LOW, AudioQuality.LOW, 65_536, 900, 8),
        AAC_HIGH("mp4a.40.2", 16, 44_100, FragmentedSongs.HIGH, AudioQuality.HIGH, 4_096),
        FLAC_16("flac", 16, 44_100, null, AudioQuality.LOSSLESS),
        FLAC_24("flac", 24, 48_000, null, AudioQuality.HI_RES_LOSSLESS)
    }

    private enum class Way { STREAM, DOWNLOAD, PICKED_FOLDER, OWN_FILE }

    /** The samples of a song, left and right in turn, as numbers of 32 bits. */
    private class Sound(val samples: DoubleArray, val rate: Int)

    /**
     * What an output got after the player was sent to [sought] ms. The output before it got the
     * song up to [before] ms, counted on when the song repeats.
     */
    private data class Heard(val sound: TakenSound, val sought: Long, val before: Long)

    @Before fun prepare() {
        app.audioOutputs = { output -> RecordedOutput(output).also { outputs += it } }
        OutputPolicy.state.clear()
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    visualizer = false,
                    equalizer = false,
                    normalization = "off",
                    bitPerfect = false,
                    downloadOnWifi = false
                )
            }
        }
        compose.awaitThePlayer(model)
    }

    @After fun restore() {
        compose.runOnIdle {
            PlaybackService.openSession?.player?.removeListener(listener)
            model.stopPlayback()
            model.settings { it.copy(offline = false, downloadFolder = "") }
        }
        app.audioOutputs = { it }
        app.library.localTracks().filter { it.id in streams.keys }.forEach { song ->
            song.localUri?.let { val _ = app.downloadFiles.delete(Uri.parse(it)) }
        }
        files.forEach(File::deleteRecursively)
    }

    // The songs

    /** A song whose samples do not repeat, so that no two places of it sound alike. */
    private fun known(kind: Kind) =
        KnownSong("${kind.bits}-bit song", kind.bits, kind.rate, kind.rate * 9) { index ->
            val mixed = (index * -0x61c8_8646_80b5_83ebL) ushr (64 - kind.bits)
            (mixed - (1L shl (kind.bits - 1))).toInt()
        }

    private fun bytes(kind: Kind): ByteArray = kind.asset?.let(FragmentedSongs::bytes)
        ?: known(kind).let { SongFiles.flac(it.bits, it.rate, it.frames, it.sample) }

    private fun sound(song: KnownSong): Sound {
        val step = (1L shl (32 - song.bits)).toDouble()
        return Sound(DoubleArray(song.samples) { song.sample(it) * step }, song.rate)
    }

    /** The times in µs of the samples of [file], each of which holds a block of sound. */
    private fun timesOf(file: ByteArray): List<Long> = read(file) { extractor ->
        buildList {
            do {
                add(extractor.sampleTime)
            } while (extractor.advance())
        }
    }

    private fun <T> read(file: ByteArray, action: (MediaExtractor) -> T): T {
        val holder = File(app.cacheDir, "decoded.m4a").also { files += it }
        holder.writeBytes(file)
        val extractor = MediaExtractor()
        extractor.setDataSource(holder.path)
        extractor.selectTrack(0)
        return try {
            action(extractor)
        } finally {
            extractor.release()
        }
    }

    /**
     * What the decoder of the phone makes of [file] from the sample of the number [from] to the end
     * of the file, or up to [enough] samples of sound. The player gives its decoder the samples of
     * another place after a seek, and empties it first. What the last samples before that left in a
     * decoder of HE-AAC is heard after it, so this one gets the samples up to the number [last],
     * and is emptied in the same way. A song that repeats counts on and begins with its first one.
     */
    private fun decoded(
        file: ByteArray,
        from: Int = 0,
        enough: Int = Int.MAX_VALUE,
        last: Int? = null
    ): Sound = read(file) { extractor ->
        val format = extractor.getTrackFormat(0)
        val codec = MediaCodec.createDecoderByType(
            checkNotNull(format.getString(MediaFormat.KEY_MIME))
        )
        codec.configure(format, null, null, 0)
        codec.start()
        if (last != null) {
            val first = maxOf(0, last + 1 - PLAYED_BEFORE)
            repeat(first) { advanceOrRepeat(extractor) }
            give(extractor, codec, last + 1 - first)
            codec.flush()
            extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            repeat(from) { val _ = extractor.advance() }
        }
        val sound = decode(extractor, codec, enough)
        codec.release()
        sound
    }

    private fun advanceOrRepeat(extractor: MediaExtractor) {
        if (!extractor.advance()) extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    }

    /**
     * Gives [codec] the next [count] samples and their end, and drops what it makes of them. It
     * waits until the decoder is through with them, because a flush takes back what it has not
     * begun.
     */
    private fun give(extractor: MediaExtractor, codec: MediaCodec, count: Int) {
        val info = MediaCodec.BufferInfo()
        var given = 0
        var done = false
        val end = System.currentTimeMillis() + 10_000
        while (!done) {
            check(System.currentTimeMillis() < end) { "The decoder of the phone took no samples" }
            val input = if (given > count) -1 else codec.dequeueInputBuffer(1_000)
            if (input >= 0 && given < count) {
                val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                codec.queueInputBuffer(input, 0, size, given * 1_000L, 0)
                advanceOrRepeat(extractor)
            } else if (input >= 0) {
                codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            if (input >= 0) given++
            val output = codec.dequeueOutputBuffer(info, 1_000)
            if (output >= 0) {
                codec.releaseOutputBuffer(output, false)
                done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            }
        }
    }

    private fun decode(extractor: MediaExtractor, codec: MediaCodec, enough: Int): Sound {
        var samples = DoubleArray(1 shl 20)
        var count = 0
        val info = MediaCodec.BufferInfo()
        var fed = false
        var done = false
        val end = System.currentTimeMillis() + 30_000
        while (!done && count < enough) {
            check(System.currentTimeMillis() < end) { "The decoder of the phone did not end" }
            val input = if (fed) -1 else codec.dequeueInputBuffer(1_000)
            if (input >= 0) {
                val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                fed = size < 0
                val flags = if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                codec.queueInputBuffer(input, 0, maxOf(size, 0), extractor.sampleTime, flags)
                val _ = extractor.advance()
            }
            val output = codec.dequeueOutputBuffer(info, 1_000)
            if (output >= 0) {
                val buffer = checkNotNull(codec.getOutputBuffer(output))
                    .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                if (count + info.size / 2 > samples.size) samples = samples.copyOf(samples.size * 2)
                repeat(info.size / 2) { samples[count++] = buffer.get() * 65_536.0 }
                codec.releaseOutputBuffer(output, false)
                done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            }
        }
        // The rate of the sound, which for HE-AAC is twice the one that the file names.
        val rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        return Sound(samples.copyOf(count), rate)
    }

    // The ways

    /** The manifest of the stream of [file] in segments, whose files are at [base]. */
    private fun manifest(kind: Kind, file: ByteArray, base: String): String {
        val index = checkNotNull(Mp4Fragments.read(file.inputStream()))
        val timeline = index.segments.joinToString("") { "<S d=\"${it.duration}\"/>" }
        val length = index.segments.sumOf { it.duration } * 1_000 / index.timescale
        return """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"
            mediaPresentationDuration="PT${length / 1_000}.${length % 1_000 + 1_000}S"
            minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011"><Period>
            <AdaptationSet mimeType="audio/mp4"><Representation id="1" codecs="${kind.codec}"
            bandwidth="320000" audioSamplingRate="${kind.rate}"><BaseURL>$base</BaseURL>
            <SegmentTemplate timescale="${index.timescale}" startNumber="1"
            initialization="init.mp4" media="seg${'$'}Number${'$'}.m4s">
            <SegmentTimeline>$timeline</SegmentTimeline></SegmentTemplate>
            </Representation></AdaptationSet></Period></MPD>"""
            .replace(Regex("PT(\\d+)\\.1(\\d{3})S"), "PT$1.$2S")
    }

    /** Puts the stream of a song of [kind] on the fake TIDAL, and gives its track. */
    private fun stream(kind: Kind): Track {
        val id = "${4_500_000 + kind.ordinal}"
        compose.runOnIdle {
            model.settings { it.copy(quality = kind.quality, mobileQuality = kind.quality) }
        }
        if (kind.asset == null) {
            val flac = FlacStream(bytes(kind))
            flac.files().forEach { (name, content) -> tidal.audio["$id/$name"] = content }
            streams[id] = flac::manifest
        } else {
            val file = bytes(kind)
            FragmentedSongs.parts(file).forEachIndexed { number, part ->
                val name = if (number == 0) "init.mp4" else "seg$number.m4s"
                tidal.audio["$id/$name"] = part
            }
            streams[id] = { base -> manifest(kind, file, base) }
        }
        tidal.manifestFor = { streams[it]?.invoke("${tidal.audioAddress}$it/") }
        return Track(id, "Seek ${kind.name}", "Seek checks", durationMs = 9_000)
    }

    private fun download(kind: Kind, folder: String): Track {
        val track = stream(kind)
        compose.runOnIdle { model.settings { it.copy(downloadFolder = folder) } }
        app.downloads.add(listOf(track))
        compose.waitUntil(60_000) { app.library.get(track.id)?.onDevice == true }
        return checkNotNull(app.library.get(track.id))
    }

    /** A file of the listener in a folder of a provider of files, as they add it. */
    private fun own(name: String, content: ByteArray): Track {
        val folder = File(app.filesDir, "documents-test/seek-test").also { files += it }
        folder.mkdirs()
        folder.resolve(name).writeBytes(content)
        val address = DocumentsContract.buildDocumentUri(
            "${app.packageName}.testdocuments",
            "root/seek-test/$name"
        )
        return runBlocking { app.importer.import(address, direct = true) }
    }

    private fun track(kind: Kind, way: Way): Track = when (way) {
        Way.STREAM -> stream(kind)

        Way.DOWNLOAD -> download(kind, "")

        Way.PICKED_FOLDER -> {
            File(app.filesDir, "documents-test/seek-downloads").also { files += it }.mkdirs()
            val tree = DocumentsContract.buildTreeDocumentUri(
                "${app.packageName}.testdocuments",
                "root/seek-downloads"
            )
            download(kind, tree.toString())
        }

        Way.OWN_FILE -> own(
            "seek-${kind.name}." + if (kind.asset == null) "flac" else "m4a",
            bytes(kind)
        )
    }

    // Playing and seeking

    private fun start(tracks: List<Track>, offline: Boolean) {
        compose.runOnIdle {
            model.settings { it.copy(offline = offline) }
            model.play(tracks, 0, "", shuffle = false)
        }
        // A short song can be over before a look finds it playing, and its end stays.
        compose.waitUntil(30_000) {
            val playback = model.state.value.playback
            (playback.playing || (playback.track?.id == tracks.first().id && ended())) &&
                playback.duration > 0 && outputs.isNotEmpty()
        }
        compose.runOnIdle { checkNotNull(PlaybackService.openSession).player.addListener(listener) }
    }

    private fun ended() = compose.runOnUiThread {
        PlaybackService.openSession?.player?.playbackState == Player.STATE_ENDED
    }

    private fun taken(output: RecordedOutput) =
        TakenSound(output.bytes(), output.encoding, output.rate)

    /** The place in ms that the player is at, which the seek bar shows. */
    private fun place(): Long = compose.runOnIdle {
        checkNotNull(PlaybackService.openSession).player.currentPosition
    }

    /**
     * A tap on the line of the seek bar, at [share] of its length. It waits until the player is
     * elsewhere, because a seek to the millisecond that the player is at opens no new output.
     */
    private fun tapOnTheSeekBar(share: Float) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("mini-player").performClick()
        // The bar merges what it holds into one node, so its line is found in the tree as it is.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("seek-track", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val wanted = compose.runOnIdle { (model.state.value.playback.duration * share).toLong() }
        compose.waitUntil(10_000) {
            compose.runOnIdle {
                val at = checkNotNull(PlaybackService.openSession).player.currentPosition
                at < wanted - 1_000 || at > wanted + 100
            }
        }
        compose.onNodeWithTag("seek-track", useUnmergedTree = true).performTouchInput {
            click(Offset(width * share, centerY))
        }
    }

    /**
     * Moves the player with [move] and takes what the new output gets. [length] is the length of
     * the song in ms, and [kind] tells how much of the output is compared.
     */
    private fun heardAfter(kind: Kind, length: Long, move: () -> Unit): Heard {
        val before = outputs.size
        val moved = moves.size
        val from = moves.lastOrNull() ?: 0
        move()
        compose.waitUntil(10_000) { moves.size > moved }
        val sought = moves.last()
        val millis = minOf(kind.listened, length - sought - 150)
        compose.waitUntil(20_000) {
            outputs.size > before &&
                taken(outputs.last()).let { it.samples >= it.rate * millis / 1_000 * 2 }
        }
        val last = taken(outputs[before - 1])
        return Heard(taken(outputs.last()), sought, from + last.samples * 500L / last.rate)
    }

    /**
     * The first frame of [song] among [frames] from which [heard] is the song, sample for sample
     * behind the first [skipped] ones of the output, or null. The first 20 ms of an output are
     * faded in, so they are always among the ones that are left out.
     */
    private fun find(
        heard: TakenSound,
        song: Sound,
        frames: IntRange,
        skipped: Int = heard.rate / 50 * 2,
        off: Int = 0
    ): Int? {
        assertEquals("The rate of the output", song.rate, heard.rate)
        for (frame in frames) {
            val from = frame * 2
            val until = minOf(heard.samples, song.samples.size - from)
            var at = skipped
            val most = off * 65_536.0
            while (at < until && abs(heard.sample(at) - song.samples[from + at]) <= most) at++
            if (at >= until && until - skipped > 4_000) return frame
        }
        return null
    }

    /** The frames of [song] that are within a second of the place [ms]. */
    private fun around(song: Sound, ms: Long): IntRange {
        val frame = (ms * song.rate / 1_000).toInt()
        return maxOf(0, frame - song.rate)..frame + song.rate
    }

    /**
     * The place in ms of a FLAC song from which [heard] is the song. Its samples are known, so
     * every one that was heard is compared with them.
     */
    private fun placeOfFlac(heard: Heard, song: Sound, what: String): Long {
        val frame = find(heard.sound, song, around(song, heard.sought))
        assertTrue(
            "$what: sought ${heard.sought} ms, and no part of the song there was heard",
            frame != null
        )
        return checkNotNull(frame) * 1_000L / song.rate
    }

    /**
     * The numbers of the samples of which one was the last that the decoder of the player had when
     * it was emptied for the seek to what is [heard]. The decoder is ahead of the output. [times]
     * are the ones of the samples.
     */
    private fun lastBefore(heard: Heard, times: List<Long>): IntRange {
        val written = (heard.before * 1_000 / times[1]).toInt()
        return written..written + AHEAD
    }

    /**
     * The place in ms of a song of AAC in [file] from which [heard] is its sound. A decoder that
     * starts inside a song returns what it makes of the samples from there on, and for HE-AAC of
     * the last one that it had before. So [heard] is held to what the decoder of the phone makes of
     * the file from the samples around that place, after each of the samples that can have been the
     * last one. A song of AAC-LC also sounds as it does from its start, behind the first blocks.
     */
    private fun placeOfAac(heard: Heard, file: ByteArray, kind: Kind, what: String): Long {
        val (sound, sought) = heard
        val times = timesOf(file)
        val at = times.indexOfLast { it <= sought * 1_000 }
        val skipped = maxOf(kind.started, sound.rate / 50 * 2)
        // The player goes on with the first sample behind the place, so that one comes first.
        val starts = listOf(at + 1, at, at - 1).filter { it in times.indices }
        val lasts = lastBefore(heard, times)
        val place = lasts.firstNotNullOfOrNull { last ->
            starts.firstNotNullOfOrNull { from ->
                val there = decoded(file, from, sound.samples + 2 * LATEST, last)
                find(sound, there, 0..LATEST, skipped, kind.off)
                    ?.let { times[from] / 1_000 + it * 1_000L / sound.rate }
            }
        }
        if (place == null) {
            keep(sound, "unheard-${kind.name}-$sought")
            fail(
                "$what: sought $sought ms, and the sound is not the one of the samples from " +
                    "there. The decoder had sample ${lasts.first} or a later one before. " +
                    unlike(sound, file, at, skipped, lasts.first)
            )
        }
        if (kind == Kind.AAC_HIGH) {
            val whole = wholes.getOrPut(file.size) { decoded(file) }
            assertTrue(
                "$what: sought $sought ms, and the sound is not the one of the song from its start",
                find(sound, whole, around(whole, sought), SKIPPED * 2) != null
            )
        }
        return checkNotNull(place)
    }

    /**
     * Keeps [heard] among the files of the run as [name], each sample as 32 bits with the low byte
     * first, so that a sound that was not found can be looked for again.
     */
    private fun keep(heard: TakenSound, name: String) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val bytes = ByteBuffer.allocate(heard.samples * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(heard.samples) { bytes.putInt(heard.sample(it).toInt()) }
        File(folder ?: return, "$name.raw").writeBytes(bytes.array())
    }

    /**
     * How far [heard] is from the sound of [file] from each sample around the one of the number
     * [at], for the message of a failed comparison: the frame at which it comes closest, and the
     * largest difference there with its place. The first [skipped] samples are left out. The
     * decoder gets the samples up to the number [last] before, and is emptied.
     */
    private fun unlike(
        heard: TakenSound,
        file: ByteArray,
        at: Int,
        skipped: Int,
        last: Int
    ): String {
        val samples = timesOf(file).indices
        return (at - 2..at + 2).filter { it in samples }.joinToString("; ") { from ->
            val there = decoded(file, from, heard.samples + 2 * LATEST, last)
            var least = Double.MAX_VALUE
            var frame = 0
            var place = 0
            for (start in 0..LATEST) {
                val until = minOf(heard.samples, there.samples.size - start * 2)
                if (until - skipped <= 4_000) break
                var most = 0.0
                var where = skipped
                var sample = skipped
                while (sample < until && most < least) {
                    val off = abs(heard.sample(sample) - there.samples[start * 2 + sample])
                    if (off > most) {
                        most = off
                        where = sample
                    }
                    sample++
                }
                if (most < least) {
                    least = most
                    frame = start
                    place = where
                }
            }
            val steps = (least / 65_536).toInt()
            "from sample ${from - at} at frame $frame: " +
                "$steps steps of 16 bits at $place of ${heard.samples}"
        }
    }

    private fun placeOf(heard: Heard, kind: Kind, what: String) = if (kind.asset == null) {
        placeOfFlac(heard, sound(known(kind)), what)
    } else {
        placeOfAac(heard, bytes(kind), kind, what)
    }

    /** A seek with the seek bar in a song of [kind] that the player got by [way]. */
    private fun seeks(kind: Kind, way: Way) {
        val what = "$kind $way"
        val track = track(kind, way)
        start(listOf(track), offline = way != Way.STREAM)
        val heard = heardAfter(kind, 9_000) { tapOnTheSeekBar(.6f) }
        val sought = heard.sought
        assertTrue("$what: the finger was at $sought ms of 9 s", sought in 4_900..5_900)
        val place = placeOf(heard, kind, what)
        assertTrue("$what: sought $sought ms, heard $place ms", abs(place - sought) <= 100)
        assertEquals(what, emptyList<String>(), faults())
    }

    /** The faults of the player. The fake TIDAL has no home page, and the screens say so. */
    private fun faults() = app.debugLog.entries()
        .filter { it.category == DebugLog.Category.ERROR && it.at >= started }.map { it.text }
        .filterNot { it.startsWith("page load failed") }

    private val started = System.currentTimeMillis()

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacLowDownload() = seeks(Kind.AAC_LOW, Way.DOWNLOAD)

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacLowDownloadInAPickedFolder() = seeks(Kind.AAC_LOW, Way.PICKED_FOLDER)

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacLowOwnFile() = seeks(Kind.AAC_LOW, Way.OWN_FILE)

    @Test fun aacLowStream() = seeks(Kind.AAC_LOW, Way.STREAM)

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacHighDownload() = seeks(Kind.AAC_HIGH, Way.DOWNLOAD)

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacHighDownloadInAPickedFolder() = seeks(Kind.AAC_HIGH, Way.PICKED_FOLDER)

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacHighOwnFile() = seeks(Kind.AAC_HIGH, Way.OWN_FILE)

    @Test fun aacHighStream() = seeks(Kind.AAC_HIGH, Way.STREAM)

    @Test fun flac16Download() = seeks(Kind.FLAC_16, Way.DOWNLOAD)

    @Test fun flac16DownloadInAPickedFolder() = seeks(Kind.FLAC_16, Way.PICKED_FOLDER)

    @Test fun flac16OwnFile() = seeks(Kind.FLAC_16, Way.OWN_FILE)

    @Test fun flac16Stream() = seeks(Kind.FLAC_16, Way.STREAM)

    @Test fun flac24Download() = seeks(Kind.FLAC_24, Way.DOWNLOAD)

    @Test fun flac24DownloadInAPickedFolder() = seeks(Kind.FLAC_24, Way.PICKED_FOLDER)

    @Test fun flac24OwnFile() = seeks(Kind.FLAC_24, Way.OWN_FILE)

    @Test fun flac24Stream() = seeks(Kind.FLAC_24, Way.STREAM)

    /**
     * The whole song from its start, and then from many places of it: around the starts of its
     * segments, in its last short one, and at its ends.
     */
    private fun manyPlaces(kind: Kind) {
        val file = bytes(kind)
        val song = decoded(file)
        val track = own("places-${kind.name}.m4a", file)
        start(listOf(track), offline = true)
        compose.waitUntil(30_000) { !model.state.value.playback.playing }
        val whole = outputs.map { taken(it) }
        assertEquals("$kind: outputs", 1, whole.size)
        assertEquals("$kind: every sample", song.samples.size, whole.single().samples)
        val fade = song.rate / 50 * 2
        val wrong = (fade until song.samples.size).firstOrNull {
            whole.single().sample(it) != song.samples[it]
        }
        assertEquals("$kind: the first wrong sample from the start", null, wrong)
        compose.runOnIdle {
            model.toggleRepeat()
            model.toggleRepeat()
            model.play(listOf(track), 0, "", shuffle = false)
        }
        compose.waitUntil(10_000) { model.state.value.playback.playing }
        // The decoder of HE-AAC needs more of the song behind a place than the end leaves of it.
        for (place in PLACES.filter { kind != Kind.AAC_LOW || it < 8_000 }) {
            val what = "$kind at $place ms"
            val heard = heardAfter(kind, 9_000) { compose.seekFromElsewhere(model, place) }
            assertEquals(what, place, heard.sought)
            val at = placeOfAac(heard, file, kind, what)
            assertTrue("$what: heard $at ms", abs(at - place) <= 100)
        }
        assertEquals("$kind", emptyList<String>(), faults())
    }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacLowSoundsTheSameFromTheStartAndAfterSeeksToManyPlaces() = manyPlaces(Kind.AAC_LOW)

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aacHighSoundsTheSameFromTheStartAndAfterSeeksToManyPlaces() = manyPlaces(
        Kind.AAC_HIGH
    )

    /**
     * The end of the song leaves other high tones in the decoder than the rest of it, and they are
     * heard after a seek back. The file is cut inside its last sample, so the one before, in which
     * the tones of the song stop, is the last that the decoder gets.
     */
    @Test fun aSeekBackFromTheEndOfASongOfHeAacIsHeardThere() {
        val song = bytes(Kind.AAC_LOW)
        start(listOf(own("ended.m4a", song.copyOf(song.size - 100))), offline = true)
        compose.seekFromElsewhere(model, 8_000)
        compose.waitUntil(20_000) { moves.isNotEmpty() && ended() }
        val heard = heardAfter(Kind.AAC_LOW, 9_000) { compose.seekFromElsewhere(model, 6_059) }
        val place = placeOfAac(heard, song, Kind.AAC_LOW, "after the end")
        assertTrue("Sought ${heard.sought} ms, heard $place ms", abs(place - 6_059) <= 100)
    }

    /**
     * A seek at [share] of the seek bar in a file of the listener that holds [content]. A song of
     * two seconds can end in the middle of the tap, and its length can change then, which starts
     * the bar anew and loses the tap. Its tap comes [afterTheEnd].
     */
    private fun seeksInFile(
        what: String,
        content: ByteArray,
        share: Float,
        afterTheEnd: Boolean = false
    ) {
        start(listOf(own("shape.m4a", content)), offline = true)
        if (afterTheEnd) compose.waitUntil(10_000) { ended() }
        val length = model.state.value.playback.duration
        val heard = heardAfter(Kind.AAC_HIGH, length) { tapOnTheSeekBar(share) }
        val sought = heard.sought
        val wanted = (length * share).toLong()
        assertTrue("$what: sought $sought of $length ms", abs(sought - wanted) < length / 12)
        val place = placeOfAac(heard, high, Kind.AAC_HIGH, what)
        assertTrue("$what: sought $sought ms, heard $place ms", abs(place - sought) <= 100)
    }

    private val high get() = FragmentedSongs.bytes(FragmentedSongs.HIGH)

    private fun startsOfSegments() =
        FragmentedSongs.boxes(high).filter { it.first == "moof" }.map { it.second }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aSeekIntoTheLastShortSegmentIsHeardThere() = seeksInFile(
        "the last segment",
        high,
        .93f
    )

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aFileOfOneSegmentIsSought() =
        seeksInFile("one segment", high.copyOf(startsOfSegments()[1]), .5f, afterTheEnd = true)

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aCutFileIsSoughtAsFarAsItIsWhole() =
        seeksInFile("a cut file", high.copyOf(startsOfSegments()[3] + 5_000), .5f)

    /** A file with a damaged box cannot be played, and its index changes nothing of that. */
    @Test fun aFileWithADamagedBoxStopsWithTheFaultOfTheFile() {
        val damaged = high.also { ByteBuffer.wrap(it).putInt(startsOfSegments()[3], 3) }
        val song = own("damaged.m4a", damaged)
        compose.runOnIdle {
            model.settings { it.copy(offline = true) }
            model.play(listOf(song), 0, "", shuffle = false)
        }
        compose.waitUntil(30_000) { faults().any { "ERROR_CODE_PARSING" in it } }
    }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun theButtonBackStartsADownloadOfAacAgain() {
        start(listOf(own("back.m4a", high)), offline = true)
        // The button starts the song again only when the player is behind its first seconds, so the
        // player is asked for its place. The output can be nearly two seconds ahead of that place,
        // as on the emulators of Android 11 and 12.
        compose.waitUntil(20_000) { place() >= 4_000 }
        val before = outputs.size
        val again = runCatching {
            compose.runOnIdle { model.previous() }
            compose.waitUntilWhileThePhoneRuns {
                outputs.size > before && taken(outputs.last()).samples >= 44_100
            }
        }.isSuccess
        assertTrue("The song went on at ${place()} ms", again && moves.last() == 0L)
        val heard = taken(outputs.last())
        val start = find(heard, decoded(high), 0..LATEST, Kind.AAC_HIGH.started)
        assertTrue("The sound after the button is not the start of the song", start == 0)
    }

    /** Two songs of AAC one after the other sound as each of them alone, with nothing between. */
    @Test fun twoDownloadsOfAacFollowEachOtherWithoutAGap() {
        // The first two segments of the song, which are four seconds of it.
        val short = high.copyOf(startsOfSegments()[2])
        val song = decoded(short)
        val tracks = listOf(own("first.m4a", short), own("second.m4a", short))
        start(tracks, offline = true)
        compose.waitUntil(40_000) {
            app.debugLog.entries().any { it.text == "queue ended" && it.at >= started }
        }
        val heard = outputs.single().let(::taken)
        assertEquals("Every sample of both", song.samples.size * 2, heard.samples)
        val fade = song.rate / 50 * 2
        val wrong = (fade until heard.samples).firstOrNull {
            heard.sample(it) != song.samples[it % song.samples.size]
        }
        assertEquals("The first wrong sample", null, wrong)
    }

    private companion object {
        /** The frames of a song from its start that a decoder inside it may differ in. */
        const val SKIPPED = 8_192

        /** The latest frame at which the sound of a sample can begin behind its first one. */
        const val LATEST = 16_384

        /** The samples that a decoder gets before it is emptied, more than HE-AAC needs. */
        const val PLAYED_BEFORE = 40

        /** The samples by which the decoder of the player can be ahead of its output. */
        const val AHEAD = 32

        /** Places in ms. The segments of the song of AAC-LC start every 2,020 ms. */
        val PLACES = listOf<Long>(
            5_555, 0, 1, 2_019, 2_021, 300, 4_040, 4_041, 6_059, 8_080, 8_500, 1_000, 6_100
        )
    }
}
