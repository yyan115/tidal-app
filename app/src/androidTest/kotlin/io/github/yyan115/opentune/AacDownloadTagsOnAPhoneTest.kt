package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.FlacMp4
import io.github.yyan115.opentune.core.Mp4Fragments
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The file that a download in High or Low quality writes, as the phone itself reads it: the media
 * reader of Android names the song and gives its cover, and the decoder of the phone makes the
 * same sound of it, sample for sample, as of the song without tags.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AacDownloadTagsOnAPhoneTest {
    @get:Rule val cleanup = LibraryCleanup()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val directory get() = File(app.filesDir, "aac-tags-test")
    private val ids = mutableListOf<String>()

    @After fun removeWhatWasMade() {
        ids.forEach { id ->
            if (app.sources.offlineFile(id).exists()) app.sources.removeOffline(id)
        }
        val _ = directory.deleteRecursively()
    }

    @Test fun aDownloadInHighQualityNamesItsSongAndSoundsTheSame() =
        check(FragmentedSongs.HIGH, "mp4a.40.2", "HIGH", "2100101")

    @Test fun aDownloadInLowQualityNamesItsSongAndSoundsTheSame() =
        check(FragmentedSongs.LOW, "mp4a.40.5", "LOW", "2100102")

    private fun check(name: String, codec: String, quality: String, id: String) {
        val original = FragmentedSongs.bytes(name)
        val track = Track(id, "Tagged Walk é", "Test Artist", "Test Album", trackNumber = 3)
        keepAsSegments(id, original, codec, quality)
        val cover = cover()
        val tagged = File(directory, "tagged.m4a")
        runBlocking {
            tagged.outputStream().use {
                app.exporter.writeDash(track, it, FlacMp4.Picture("image/jpeg", cover))
            }
        }
        MediaMetadataRetriever().use { reader ->
            reader.setDataSource(tagged.path)
            fun said(key: Int) = reader.extractMetadata(key)
            assertEquals(
                listOf(track.title, track.artist, track.album, "3"),
                listOf(
                    said(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    said(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    said(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    said(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')
                )
            )
            assertArrayEquals(cover, reader.embeddedPicture)
        }
        val plain = File(directory, "plain.m4a").apply { writeBytes(original) }
        val sound = decoded(plain)
        // Nine seconds of one channel of 16 bits at 44100 Hz are more than this.
        assertTrue("The decoder gave ${sound.size} bytes", sound.size > 700_000)
        assertArrayEquals(sound, decoded(tagged))
        playsAndTakesASeek(tagged)
    }

    /**
     * The player library still finds the index of the file, which lies behind the cover now, and
     * moves in the song with it.
     */
    private fun playsAndTakesASeek(file: File) {
        val player = onMain {
            ExoPlayer.Builder(app).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                prepare()
            }
        }
        try {
            waitUntil("the file is ready") { player.playbackState == Player.STATE_READY }
            assertTrue("The file takes no seek", onMain { player.isCurrentMediaItemSeekable })
            onMain {
                player.seekTo(6_000)
                player.play()
            }
            waitUntil("the song reaches its end") {
                check(player.playerError == null) { "${player.playerError}" }
                player.playbackState == Player.STATE_ENDED
            }
        } finally {
            onMain { player.release() }
        }
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            result = runCatching(action)
        }
        return checkNotNull(result).getOrThrow()
    }

    private fun waitUntil(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!onMain(done)) {
            check(System.nanoTime() < end) { "Not reached: $what" }
            Thread.sleep(20)
        }
    }

    /** Keeps [file] in the cache of the app as the segments of a download. */
    private fun keepAsSegments(id: String, file: ByteArray, codec: String, quality: String) {
        ids += id
        directory.mkdirs()
        FragmentedSongs.parts(file).forEachIndexed { number, part ->
            val segment = if (number == 0) "init.mp4" else "seg$number.m4s"
            File(directory, segment).writeBytes(part)
        }
        val index = checkNotNull(Mp4Fragments.read(file.inputStream()))
        val timeline = index.segments.joinToString("") { "<S d=\"${it.duration}\"/>" }
        val length = index.segments.sumOf { it.duration } * 1_000 / index.timescale
        val manifest = """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011"
            type="static" mediaPresentationDuration="PT${length / 1_000 + 1}S" minBufferTime="PT1S"
            profiles="urn:mpeg:dash:profile:isoff-live:2011"><Period>
            <AdaptationSet mimeType="audio/mp4"><Representation id="1" codecs="$codec"
            bandwidth="320000" audioSamplingRate="44100">
            <BaseURL>${Uri.fromFile(directory)}/</BaseURL>
            <SegmentTemplate timescale="${index.timescale}" startNumber="1"
            initialization="init.mp4" media="seg${'$'}Number${'$'}.m4s">
            <SegmentTimeline>$timeline</SegmentTimeline></SegmentTemplate>
            </Representation></AdaptationSet></Period></MPD>"""
        val stream = StreamInfo(
            dashManifest = manifest,
            mimeType = MimeTypes.APPLICATION_MPD,
            codec = codec,
            quality = quality,
            bitDepth = 16,
            sampleRate = 44_100
        )
        val item = MediaItem.Builder().setUri(app.sources.manifestUri(stream))
            .setMimeType(MimeTypes.APPLICATION_MPD).build()
        DashDownloader.Factory(app.sources.downloadSource()).setExecutor { it.run() }
            .create(item).download(null)
        app.sources.saveOffline(id, stream)
    }

    /** A cover as large as a detailed one of TIDAL, which lies in front of the sound. */
    private fun cover(): ByteArray {
        val random = Random(1)
        val side = 640
        val picture = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val line = IntArray(side)
        for (y in 0 until side) {
            for (x in 0 until side) line[x] = random.nextInt() or (0xff shl 24)
            picture.setPixels(line, 0, side, 0, y, side, 1)
        }
        val out = ByteArrayOutputStream()
        assertTrue(picture.compress(Bitmap.CompressFormat.JPEG, 90, out))
        picture.recycle()
        return out.toByteArray()
    }

    /** What the decoder of the phone makes of a whole file. */
    private fun decoded(file: File): ByteArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        extractor.selectTrack(0)
        val format = extractor.getTrackFormat(0)
        val codec = MediaCodec.createDecoderByType(
            checkNotNull(format.getString(MediaFormat.KEY_MIME))
        )
        codec.configure(format, null, null, 0)
        codec.start()
        val sound = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var given = false
        val deadline = System.nanoTime() + 60_000_000_000L
        while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
            check(System.nanoTime() < deadline) {
                "The decoder did not reach the end of ${file.name}"
            }
            val input = if (given) -1 else codec.dequeueInputBuffer(1_000)
            if (input >= 0) {
                val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                if (size < 0) {
                    codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    given = true
                } else {
                    codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                    val _ = extractor.advance()
                }
            }
            val output = codec.dequeueOutputBuffer(info, 1_000)
            if (output >= 0) {
                val buffer = checkNotNull(codec.getOutputBuffer(output))
                buffer.position(info.offset)
                val bytes = ByteArray(info.size)
                buffer.get(bytes)
                sound.write(bytes)
                codec.releaseOutputBuffer(output, false)
            }
        }
        codec.stop()
        codec.release()
        extractor.release()
        return sound.toByteArray()
    }
}
