package io.github.yyan115.opentune.playback

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.Loader
import io.github.yyan115.opentune.core.ServiceException
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** What kind of failure stopped the player. */
@OptIn(UnstableApi::class)
object PlaybackFailures {
    /**
     * Whether the failure comes from a lost connection: the player could not reach the server at
     * all. A server that answers with an error, a file that is gone and a file that cannot be read
     * are other failures.
     */
    fun isNoConnection(errorCode: Int, causes: List<Throwable>): Boolean {
        if (causes.any { it is FileNotFoundException }) return false
        if (errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        ) {
            return true
        }
        return causes.any {
            it is UnknownHostException || it is SocketTimeoutException || it is SocketException
        }
    }

    fun isNoConnection(error: PlaybackException): Boolean =
        isNoConnection(error.errorCode, chain(error))

    /** What a failure tells about the song, and how often the same song is tried again for it. */
    enum class Kind(val tries: Int) {
        /** It passes by, as a lost connection does. The song waits for as long as it takes. */
        PASSING(0),

        /** The phone failed: a decoder did not start, or the output did not open. */
        PHONE(3),

        /**
         * The phone or the song. A decoder reports a damaged file in the same way as the end of
         * its own service.
         */
        UNCLEAR(1),

        /** The song cannot play, as when its file is gone. Another try finds the same song. */
        SONG(0)
    }

    private val ofThePhone = setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED
    )

    /** The [Kind] of a failure of a song. [onDevice] says whether its audio is on the device. */
    fun kind(error: PlaybackException, onDevice: Boolean): Kind =
        kind(error.errorCode, chain(error), onDevice)

    fun kind(errorCode: Int, causes: List<Throwable>, onDevice: Boolean): Kind = when {
        errorCode in ofThePhone -> Kind.PHONE

        // Nothing in the song is audio that the phone decodes. A decoder that returned nothing
        // has the error code of one that failed.
        causes.any { it is NoPlayableAudioException || it is SilentDecoderException } -> Kind.SONG

        // The player reports the call of a decoder whose service has ended as an error of its own.
        errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK -> Kind.UNCLEAR

        onDevice && isOfTheFile(causes) -> Kind.SONG

        passes(errorCode, causes) -> Kind.PASSING

        else -> Kind.SONG
    }

    /**
     * A lost connection or an overloaded server passes by, and an expired stream address is
     * replaced when the player prepares again. Other failures, such as a track that no longer
     * exists, do not pass.
     */
    private fun passes(errorCode: Int, causes: List<Throwable>): Boolean {
        // A file that is gone stays gone, so another try cannot help.
        if (causes.any { it is FileNotFoundException }) return false
        causes.filterIsInstance<ServiceException>().firstOrNull()?.let {
            return it.status == 429 || it.status in 500..599
        }
        causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.let {
            return it.responseCode == 403 || it.responseCode == 429 || it.responseCode in 500..599
        }
        return errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            causes.any { it is IOException }
    }

    /**
     * Whether [error] is a fault of the file when the audio is on the device: the file is gone, the
     * app may not read it, it ends too early, or the reader does not know it or stumbles over it.
     * Another try finds the same file. For a stream such a failure can pass by, because its answer
     * can be cut off or come from the login page of a network.
     */
    fun isOfTheFile(error: Throwable): Boolean = isOfTheFile(chain(error))

    private fun isOfTheFile(causes: List<Throwable>) = causes.any {
        it is FileNotFoundException || it is SecurityException || it is EOFException ||
            it is ParserException || it is Loader.UnexpectedLoaderException ||
            (it as? DataSourceException)?.reason ==
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
    }

    private val withoutPlayableAudio = setOf(
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
    )

    /**
     * Whether the message for [error] is that the file on the device cannot be read. A decoder
     * that Android took away for another app says nothing about the file.
     */
    fun isUnreadableFile(error: PlaybackException): Boolean =
        isUnreadableFile(error.errorCode, chain(error))

    fun isUnreadableFile(errorCode: Int, causes: List<Throwable>): Boolean =
        errorCode in withoutPlayableAudio || isOfTheFile(causes)

    private fun chain(error: Throwable) = generateSequence(error) { it.cause }.toList()
}
