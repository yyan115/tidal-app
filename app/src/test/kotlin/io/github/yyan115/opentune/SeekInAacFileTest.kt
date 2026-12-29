package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.TestUtil
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.SongExtractors
import io.github.yyan115.opentune.playback.SongFileReader
import io.github.yyan115.opentune.playback.reopenOutput
import io.github.yyan115.opentune.playback.skipBack
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Songs in AAC on the device, which are fragmented MP4 files without an index, as version 0.8.5
 * wrote them. The player finds the places of their segments, and every way to move in a song goes
 * to its place. The outputs of these tests take AAC as it is, so what they get are the samples of
 * the file, and each sample says where in the song it lies.
 */
@UnstableApi
class SeekInAacFileTest : PlayerBase() {
    private val context = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val heard = mutableListOf<Pair<Long, ByteArray>>()

    /** The samples of the song that plays, each with its time in the song. */
    private var samples = emptyList<Pair<Long, ByteArray>>()

    @Before fun hearTheOutputs() {
        h.kill()
        h.heard = heard
        h.takesAac = true
        h.build()
    }

    /** The samples of [file], as a reader gets them that reads it from its start to its end. */
    private fun samplesOf(file: ByteArray): List<Pair<Long, ByteArray>> {
        val extractor = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
        val track = TestUtil.extractAllSamplesFromByteArray(extractor, file).trackOutputs.valueAt(0)
        return List(track.sampleCount) { track.getSampleTimeUs(it) to track.getSampleData(it) }
    }

    /** The player playing in the song of [name]. */
    private fun play(name: String) {
        val bytes = FragmentedSongs.bytes(name)
        samples = samplesOf(bytes)
        h.setQueue(listOf(h.songs.add(name, "m4a", bytes)))
        h.settle()
        h.player.play()
        h.playFor(500)
    }

    /**
     * Moves the player with [move] to the place [at] in milliseconds, and holds what it then hears
     * to the samples of the song from that place on.
     */
    private fun goes(at: Long, what: String, move: () -> Unit) {
        heard.clear()
        move()
        h.settle()
        val place = h.player.currentPosition
        assertTrue("$what: the player is at $place and not at $at", place in at - 100..at + 100)
        h.playFor(300)
        hears(at, what)
    }

    /**
     * Holds what the outputs took to the samples of the song: it begins with the sample of the
     * place [at] and goes on with every one that follows it.
     */
    private fun hears(at: Long, what: String) {
        assertEquals("$what: the errors of the player", emptyList<Throwable>(), h.errors)
        val got = heard.map { it.second }.fold(ByteArray(0), ByteArray::plus)
        assertTrue("$what: nothing was heard", got.isNotEmpty())
        val from = samples.indexOfFirst { (_, sample) ->
            sample.size <= got.size && sample.contentEquals(got.copyOf(sample.size))
        }
        assertTrue("$what: what was heard is no part of the song", from >= 0)
        val time = samples[from].first / 1_000
        assertTrue("$what: the sound begins at $time ms and not at $at", time in at - 100..at + 100)
        val song = samples.drop(from).fold(ByteArray(0)) { all, (_, sample) ->
            if (all.size < got.size) all + sample else all
        }
        assertArrayEquals("$what: the sound from $time ms on", song.copyOf(got.size), got)
    }

    /** The length of a song, which holds the silence that the encoder put around it. */
    private fun assertWhole(length: Long, what: String) = assertTrue(
        "$what lasts $length ms",
        length in FragmentedSongs.MILLIS..FragmentedSongs.MILLIS + 200
    )

    // Fixes: Seek bar without effect in songs downloaded in AAC
    // Fixes the kind (table): Seek bar without effect in songs downloaded in AAC
    @Test fun everyWayToMoveInASongOfAacGoesToItsPlace() {
        for (name in FragmentedSongs.both) {
            play(name)
            assertWhole(h.player.duration, name)
            assertTrue("$name has a seek bar in a car", h.player.isCurrentMediaItemSeekable)
            goes(6_000, "the seek bar in $name") { h.player.seekTo(6_000) }
            // The buttons of a car and of a headset, and a line of the lyrics.
            val back = h.player.currentPosition - h.player.seekBackIncrement
            goes(back, "back in $name") { h.player.seekBack() }
            goes(8_000, "a line of the lyrics of $name") { h.player.seekTo(8_000) }
            goes(0, "the button back late in $name") { h.player.skipBack() }
            goes(4_000, "forward again in $name") { h.player.seekTo(4_000) }
            val here = h.player.currentPosition
            goes(here, "a new output in $name") { h.player.reopenOutput() }
        }
    }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aSongOfAacGoesOnAtItsSavedPlaceAfterTheAppWasClosed() {
        for (name in FragmentedSongs.both) {
            play(name)
            h.player.pause()
            goes(6_000, "the seek before the end in $name") { h.player.seekTo(6_000) }
            h.stop()
            heard.clear()
            assertTrue(h.restore())
            h.settle()
            val place = h.player.currentPosition
            assertTrue("$name stands at $place after the start", place in 5_900..6_100)
            h.player.play()
            h.playFor(300)
            hears(6_000, "the sound of $name after the start")
        }
    }

    @Test fun aCutFilePlaysToItsCutAndIsMovedInUpToThere() {
        val bytes = FragmentedSongs.bytes(FragmentedSongs.HIGH)
        val fourth = moofsOf(bytes)[3].toInt()
        // Half of the sound of the fourth segment is missing.
        val cut = bytes.copyOf(fourth + 40_000)
        samples = samplesOf(bytes)
        h.setQueue(listOf(h.songs.add("cut", "m4a", cut)))
        h.settle()
        h.player.play()
        h.playFor(500)
        goes(3_000, "a seek in a cut file") { h.player.seekTo(3_000) }
        h.playFor(10_000)
        assertEquals("The errors of the player", emptyList<Throwable>(), h.errors)
        assertEquals(Player.STATE_ENDED, h.player.playbackState)
        val played = heard.fold(0) { all, block -> all + block.second.size }
        val whole = samplesOf(bytes.copyOf(fourth))
            .filter { it.first >= 3_000_000 }.sumOf { it.second.size }
        assertTrue("$played bytes of sound, and the whole segments hold $whole", played > whole)
    }

    private fun file(name: String, bytes: ByteArray) =
        File(context.filesDir, name).also { it.writeBytes(bytes) }

    private fun seekMap(file: File, readers: SongExtractors): SeekMap {
        val uri = Uri.fromFile(file)
        val reader = readers.createExtractors(uri, emptyMap()).first { candidate: Extractor ->
            val source = FileDataSource()
            val length = source.open(DataSpec(uri))
            val input = DefaultExtractorInput(source, 0, length)
            val fits = runCatching { candidate.sniff(input) }.getOrDefault(false)
            source.close()
            fits
        }
        return TestUtil.extractSeekMap(reader, FakeExtractorOutput(), FileDataSource(), uri)
    }

    private fun moofsOf(bytes: ByteArray) =
        FragmentedSongs.boxes(bytes).filter { it.first == "moof" }.map { it.second.toLong() }

    private fun placeAt(map: SeekMap, ms: Long) = map.getSeekPoints(ms * 1_000).first.position

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun theReadersNameThePlaceOfEverySegment() {
        for (name in FragmentedSongs.both) {
            val bytes = FragmentedSongs.bytes(name)
            val map = seekMap(file(name, bytes), SongExtractors(context))
            assertTrue(name, map.isSeekable)
            assertWhole(map.durationUs / 1_000, name)
            assertEquals(
                name,
                moofsOf(bytes),
                (0L..9_000L step 500).map { placeAt(map, it) }.distinct()
            )
            // The readers of the player library alone find no place, so the cure is the app's.
            assertTrue(name, !seekMap(file(name, bytes), SongExtractors()).isSeekable)
        }
    }

    @Test fun theLengthOfAFileOfTheListenerIsKnown() {
        for (name in FragmentedSongs.both) {
            val song = file(name, FragmentedSongs.bytes(name))
            val found = SongFileReader(context).read(Uri.fromFile(song))
            assertWhole(found.durationMs ?: 0, name)
        }
    }

    @Test fun aCutOrDamagedFileIsMovedInAsFarAsItIsWhole() {
        val name = FragmentedSongs.HIGH
        val bytes = FragmentedSongs.bytes(name)
        val places = moofsOf(bytes)
        val damaged = bytes.copyOf().also { ByteBuffer.wrap(it).putInt(places[3].toInt(), 3) }
        val cases = mapOf(
            "cut in the fourth segment" to (bytes.copyOf(places[3].toInt() + 5_000) to 3),
            "a damaged fourth segment" to (damaged to 3),
            "one segment alone" to (bytes.copyOf(places[1].toInt()) to 1)
        )
        for ((case, file) in cases) {
            val map = seekMap(file(name, file.first), SongExtractors(context))
            assertTrue(case, map.isSeekable)
            assertEquals(
                case,
                places.take(file.second),
                (0L..9_000L step 500).map { placeAt(map, it) }.distinct()
            )
            assertTrue(case, map.durationUs != C.TIME_UNSET)
        }
    }
}
