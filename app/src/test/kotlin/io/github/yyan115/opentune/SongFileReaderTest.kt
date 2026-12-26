package io.github.yyan115.opentune

import android.content.Context
import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.LocalImporter
import io.github.yyan115.opentune.playback.SongFileReader
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the library says about a song file: the codec, the depth, the rate and the length. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongFileReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val reader = SongFileReader(ApplicationProvider.getApplicationContext<Context>())

    private fun bytes(kind: SongKind) = kind.file { File("src/androidTest/assets/$it").readBytes() }

    private fun read(bytes: ByteArray) =
        reader.read(Uri.fromFile(folder.newFile().apply { writeBytes(bytes) }))

    // Fixes the kind (table): Wrong format or length shown for some song files
    @Test fun aFileOfEveryKindIsReadWithItsFormatAndItsLength() {
        for (kind in SongKinds.all.filter { it.readable }) {
            val song = read(bytes(kind))
            val codec = kind.codec ?: "audio/raw"
            assertEquals("$kind: codec", codec, song.format.sampleMimeType)
            assertEquals("$kind: rate", kind.rate, song.sampleRate)
            if (kind.codec == null || kind.codec in listOf("audio/flac", "audio/alac")) {
                assertEquals("$kind: bits", kind.bits, song.bits)
            }
            // An AMR file does not tell its length, and Android counts its blocks.
            val length = song.durationMs ?: kind.millis.takeIf { kind.name == "AMR" }
            assertEquals("$kind: length", kind.millis.toDouble(), length?.toDouble() ?: 0.0, 40.0)
            if (kind.pcm != null) {
                assertEquals("$kind: kbps", kind.rate / 1_000 * 2 * kind.pcm.bits, song.bitrateKbps)
            }
        }
    }

    @Test fun aFileThatThePlayerCannotReadIsRefused() {
        for (kind in SongKinds.all.filterNot { it.readable }) {
            assertThrows("$kind", IOException::class.java) { val _ = read(bytes(kind)) }
        }
    }

    /** The library reads thousands of files, and each way through a file costs time. */
    @Test fun aFileIsOpenedOnceWhenItsStartTellsItsFormatAndAndroidItsLength() {
        val storage = FakeStorage.install(ApplicationProvider.getApplicationContext())
        for (kind in SongKinds.all.filter { it.readable }.distinctBy { it.extension to it.codec }) {
            val file = storage.put("song.${kind.extension}", bytes(kind))
            storage.opened.clear()
            val whole = reader.read(file)
            val openings = storage.opened.size
            storage.opened.clear()
            val song = reader.read(file, lengthKnown = true) { false }!!
            assertEquals("$kind", whole.format, song.format)
            assertEquals("$kind", whole.bitrateKbps, song.bitrateKbps)
            assertTrue(
                "$kind: ${storage.opened.size} of $openings",
                storage.opened.size <= openings
            )
            // The end of an OGG file tells its length, and the reader does not go there.
            if (kind.extension == "ogg") assertEquals("$kind", 1, storage.opened.size)
            // The start of the file can be enough, and the reader does not begin then.
            storage.opened.clear()
            var start = ByteArray(0)
            assertNull(
                reader.read(file, lengthKnown = true) {
                    start = it
                    true
                }
            )
            assertArrayEquals("$kind", bytes(kind).copyOf(128), start)
            assertEquals(1, storage.opened.size)
        }
    }

    @Test fun theReaderAsksNoServerForAFile() {
        val address = Uri.parse("https://example.com/song.flac")
        val refused = assertThrows(IOException::class.java) { val _ = reader.read(address) }
        assertEquals("PlaceholderDataSource cannot be opened", refused.message)
    }

    /**
     * An M4A file with [count] empty parts before its description. A part is too long to be read
     * over, so the reader jumps to the place behind it.
     */
    private fun withEmptyParts(song: ByteArray, count: Int): Uri {
        val description = String(song, Charsets.ISO_8859_1).lastIndexOf("moov") - 4
        val file = folder.newFile()
        RandomAccessFile(file, "rw").use { out ->
            out.write(song, 0, description)
            repeat(count) {
                val start = out.filePointer
                out.writeInt(EMPTY_PART)
                out.writeBytes("free")
                out.seek(start + EMPTY_PART)
            }
            out.write(song, description, song.size - description)
        }
        return Uri.fromFile(file)
    }

    /** The start of the file is the first of the hundred places that the reader goes to. */
    @Test fun aFileIsReadFromAHundredPlacesAtMost() {
        val kind = SongKinds.all.first { it.readable && it.extension == "m4a" }
        for (places in listOf(1, 99, 100)) {
            val song = reader.read(withEmptyParts(bytes(kind), places - 1))
            assertEquals("$places places", kind.rate, song.sampleRate)
        }
        val endless = withEmptyParts(bytes(kind), 100)
        assertThrows(IOException::class.java) { val _ = reader.read(endless) }
    }

    /** A damaged file is read or refused, and a size that it names never ends the app. */
    @Test fun aDamagedFileIsReadOrRefused() {
        val random = Random(3)
        for (kind in SongKinds.all.filter { it.readable }.distinctBy { it.extension to it.codec }) {
            val whole = bytes(kind)
            repeat(20) { round ->
                val data = whole.copyOf(
                    if (round % 4 ==
                        0
                    ) {
                        random.nextInt(whole.size)
                    } else {
                        whole.size
                    }
                )
                // The description lies at the start of most files and at the end of an M4A file.
                repeat(6) {
                    val at = random.nextInt(minOf(600, data.size + 1))
                    val place = if (kind.extension == "m4a") data.size - 1 - at else at
                    if (place in data.indices) data[place] = random.nextInt().toByte()
                }
                try {
                    val _ = read(data)
                } catch (_: IOException) {
                    //noinspection SilentCatch: a damaged file may be refused
                }
            }
        }
    }

    // Fixes the kind (table): Wrong format or length shown for some song files
    @Test fun everyTypeOfAudioOfThePlayerLibraryHasTheNameOfACodec() {
        val containers = setOf("MP4", "MATROSKA", "WEBM", "OGG", "WAV", "MIDI", "EXOPLAYER_MIDI")
        val types = MimeTypes::class.java.fields.filter { it.name.startsWith("AUDIO_") }
            .associate { it.name.removePrefix("AUDIO_") to it.get(null) as String }
        assertEquals(
            mapOf(
                "AAC" to "AAC",
                "AC3" to "AC3",
                "AC4" to "AC4",
                "ALAC" to "ALAC",
                "ALAW" to "G.711",
                "AMR" to "AMR",
                "AMR_NB" to "AMR",
                "AMR_WB" to "AMR-WB",
                "DSD" to "DSD",
                "DTS" to "DTS",
                "DTS_EXPRESS" to "DTS",
                "DTS_HD" to "DTS",
                "DTS_UHD_P2" to "DTS",
                "DTS_X" to "DTS",
                "E_AC3" to "EAC3",
                "E_AC3_JOC" to "EAC3-JOC",
                "FLAC" to "FLAC",
                "IAMF" to "IAMF",
                "MLAW" to "G.711",
                "MPEG" to "MP3",
                "MPEGH_MHA1" to "MHA1",
                "MPEGH_MHM1" to "MHM1",
                "MPEG_L1" to "MP1",
                "MPEG_L2" to "MP2",
                "MSGSM" to "GSM",
                "OPUS" to "Opus",
                "RAW" to "PCM",
                "TRUEHD" to "TrueHD",
                "UNKNOWN" to "UNKNOWN",
                "VORBIS" to "Vorbis"
            ),
            (types - containers).mapValues { LocalImporter.codecName(it.value) }.toSortedMap()
        )
    }

    private companion object {
        const val EMPTY_PART = 300_000
    }
}
