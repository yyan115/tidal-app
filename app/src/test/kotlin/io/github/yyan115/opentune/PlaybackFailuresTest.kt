package io.github.yyan115.opentune

import androidx.media3.common.PlaybackException
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.playback.PlaybackFailures
import io.github.yyan115.opentune.playback.PlaybackFailures.Kind
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
            assertEquals(
                name,
                expected[name] ?: Kind.SONG,
                PlaybackFailures.kind(code, emptyList())
            )
        }
        // A decoder that does not start can report an error of a file as its reason. The phone
        // failed all the same.
        assertEquals(
            Kind.PHONE,
            PlaybackFailures.kind(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                listOf(IllegalStateException("decoder"), IOException("c2.android.flac.decoder"))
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
                    listOf(IOException("wrapper"), ServiceException(status, "answer"))
                )
            )
        }
    }

    @Test fun aFileThatIsGoneIsAFailureOfTheSongAndAnotherErrorOfReadingPassesBy() {
        val code = PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        assertEquals(
            Kind.SONG,
            PlaybackFailures.kind(
                code,
                listOf(IOException("wrapper"), FileNotFoundException("gone"))
            )
        )
        assertEquals(Kind.PASSING, PlaybackFailures.kind(code, listOf(IOException("cut off"))))
        assertEquals(Kind.SONG, PlaybackFailures.kind(code, listOf(IllegalStateException("song"))))
    }
}
