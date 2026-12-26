package io.github.yyan115.opentune

import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.exoplayer.upstream.Loader
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.playback.NoPlayableAudioException
import io.github.yyan115.opentune.playback.PlaybackFailures
import io.github.yyan115.opentune.playback.PlaybackFailures.Kind
import io.github.yyan115.opentune.playback.SilentDecoderException
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PlaybackFailuresTest {
    private val unspecified = PlaybackException.ERROR_CODE_UNSPECIFIED

    @Test fun aServerThatCannotBeReachedIsNoConnection() {
        assertTrue(
            PlaybackFailures.isNoConnection(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                emptyList()
            )
        )
        assertTrue(
            PlaybackFailures.isNoConnection(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                emptyList()
            )
        )
        assertTrue(
            PlaybackFailures.isNoConnection(
                unspecified,
                listOf(UnknownHostException("api.tidal.com"))
            )
        )
        assertTrue(
            PlaybackFailures.isNoConnection(
                unspecified,
                listOf(IOException("wrapper"), ConnectException("Network is unreachable"))
            )
        )
        assertTrue(
            PlaybackFailures.isNoConnection(unspecified, listOf(SocketTimeoutException("timeout")))
        )
    }

    @Test fun otherFailuresAreNotNoConnection() {
        assertFalse(PlaybackFailures.isNoConnection(unspecified, emptyList()))
        assertFalse(
            PlaybackFailures.isNoConnection(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                listOf(IOException("Response code: 500"))
            )
        )
        assertFalse(
            PlaybackFailures.isNoConnection(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                listOf(IllegalStateException("decoder"))
            )
        )
    }

    @Test fun aMissingFileIsNeverNoConnection() {
        assertFalse(
            PlaybackFailures.isNoConnection(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                listOf(FileNotFoundException("gone"))
            )
        )
        assertFalse(
            PlaybackFailures.isNoConnection(
                unspecified,
                listOf(FileNotFoundException("gone"), ConnectException())
            )
        )
    }

    /** Every error code of the player library, by its name. */
    private val codes = PlaybackException::class.java.fields
        .filter { it.name.startsWith("ERROR_CODE_") }
        .associate { it.name.removePrefix("ERROR_CODE_") to it.getInt(null) }

    // Fixes the kind (table): Song skipped after a short failure of the decoder or sound output
    @Test fun everyErrorCodeThatNamesAPartOfThePhonePlaysTheSongAgain() {
        val expected = mapOf(
            "FAILED_RUNTIME_CHECK" to Kind.UNCLEAR,
            "DECODER_INIT_FAILED" to Kind.PHONE,
            "DECODER_QUERY_FAILED" to Kind.PHONE,
            "DECODING_FAILED" to Kind.UNCLEAR,
            "DECODING_RESOURCES_RECLAIMED" to Kind.PHONE,
            "AUDIO_TRACK_INIT_FAILED" to Kind.PHONE,
            "AUDIO_TRACK_WRITE_FAILED" to Kind.PHONE,
            "AUDIO_TRACK_OFFLOAD_INIT_FAILED" to Kind.PHONE,
            "AUDIO_TRACK_OFFLOAD_WRITE_FAILED" to Kind.PHONE,
            "IO_NETWORK_CONNECTION_FAILED" to Kind.PASSING,
            "IO_NETWORK_CONNECTION_TIMEOUT" to Kind.PASSING
        )
        assertEquals(emptySet<String>(), expected.keys - codes.keys)
        for ((name, code) in codes) {
            for (onDevice in listOf(false, true)) {
                assertEquals(
                    "$name, on the device $onDevice",
                    expected[name] ?: Kind.SONG,
                    PlaybackFailures.kind(code, emptyList(), onDevice)
                )
            }
        }
        // A decoder that does not start can report an error of a file as its reason. The phone
        // failed all the same.
        assertEquals(
            Kind.PHONE,
            PlaybackFailures.kind(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                listOf(IllegalStateException("decoder"), IOException("c2.android.flac.decoder")),
                onDevice = true
            )
        )
        assertTrue("The phone gets more tries", Kind.PHONE.tries > Kind.UNCLEAR.tries)
        assertTrue("A damaged file is tried again once", Kind.UNCLEAR.tries == 1)
    }

    @Test fun aServerThatIsOverloadedPassesByAndOneThatRefusesTheSongDoesNot() {
        val answers = mapOf(
            400 to Kind.SONG, 401 to Kind.SONG, 404 to Kind.SONG, 428 to Kind.SONG,
            429 to Kind.PASSING, 430 to Kind.SONG, 499 to Kind.SONG, 500 to Kind.PASSING,
            599 to Kind.PASSING, 600 to Kind.SONG
        )
        for ((status, kind) in answers) {
            assertEquals(
                "HTTP $status",
                kind,
                PlaybackFailures.kind(
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    listOf(IOException("wrapper"), ServiceException(status, "answer")),
                    onDevice = false
                )
            )
        }
    }

    /**
     * What a failure tells about a song from TIDAL and about a file on the device, and whether the
     * message for it is that the file cannot be read.
     */
    private class Row(
        val name: String,
        val stream: Kind,
        val file: Kind,
        val unreadable: Boolean,
        val code: Int,
        vararg val causes: Throwable
    )

    private val io = PlaybackException.ERROR_CODE_IO_UNSPECIFIED
    private val behind = PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
    private val malformed = PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
    private val unknown = PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
    private val decoding = PlaybackException.ERROR_CODE_DECODING_FAILED
    private val format = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
    private val output = PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
    private val taken = PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
    private val damaged = ParserException.createForMalformedContainer("test", null)
    private val noReader = ParserException.createForUnsupportedContainerFeature("test")
    private val stumbled = Loader.UnexpectedLoaderException(IndexOutOfBoundsException())

    private val rows = listOf(
        Row("damaged", Kind.PASSING, Kind.SONG, true, malformed, damaged),
        Row("unknown container", Kind.PASSING, Kind.SONG, true, unknown, noReader),
        Row("cut short", Kind.PASSING, Kind.SONG, true, io, IOException(), EOFException()),
        Row("behind the end", Kind.PASSING, Kind.SONG, true, behind, DataSourceException(behind)),
        Row("not allowed", Kind.PASSING, Kind.SONG, true, io, IOException(), SecurityException()),
        Row("reader stumbles", Kind.PASSING, Kind.SONG, true, io, stumbled),
        Row("gone", Kind.SONG, Kind.SONG, true, io, IOException(), FileNotFoundException()),
        Row("no audio", Kind.SONG, Kind.SONG, true, unknown, NoPlayableAudioException("test")),
        Row("silent decoder", Kind.SONG, Kind.SONG, true, decoding, SilentDecoderException()),
        Row("no decoder", Kind.SONG, Kind.SONG, true, format, IllegalStateException()),
        Row("not a failure of reading", Kind.SONG, Kind.SONG, false, io, IllegalStateException()),
        Row("decoder failed", Kind.UNCLEAR, Kind.UNCLEAR, true, decoding, IllegalStateException()),
        Row("decoder taken away", Kind.PHONE, Kind.PHONE, false, taken, IllegalStateException()),
        Row("output closed", Kind.PHONE, Kind.PHONE, false, output, IllegalStateException()),
        Row("cut off", Kind.PASSING, Kind.PASSING, false, io, IOException())
    )

    // Fixes the kind (table): Playback stopping at a song file that cannot be read
    @Test fun aFileThatCannotPlayIsAFaultOfTheSongAndAPhoneThatFailedKeepsItsTries() {
        for (row in rows) {
            val causes = row.causes.toList()
            assertEquals("${row.name}, TIDAL", row.stream, kindOf(row, onDevice = false))
            assertEquals("${row.name}, file", row.file, kindOf(row, onDevice = true))
            assertEquals(
                row.name,
                row.unreadable,
                PlaybackFailures.isUnreadableFile(row.code, causes)
            )
        }
    }

    private fun kindOf(row: Row, onDevice: Boolean) =
        PlaybackFailures.kind(row.code, row.causes.toList(), onDevice)
}
