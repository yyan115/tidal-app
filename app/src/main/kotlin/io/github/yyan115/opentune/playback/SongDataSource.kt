package io.github.yyan115.opentune.playback

import android.content.ContentResolver
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Reads a file of the device from [files], which reads it where it is, and every other song from
 * [streams], which keeps a copy of what it reads in the cache of the streams.
 *
 * The cache names a copy by the address of the song. A file keeps its address when another file
 * takes its place, such as a copy of an album in a higher quality, and a copy in the cache would
 * play the song that was there before. A file that is on the device also needs no second copy.
 */
@UnstableApi
class SongDataSource(private val files: DataSource, private val streams: DataSource) : DataSource {
    private var source: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        files.addTransferListener(transferListener)
        streams.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val chosen = if (isFile(dataSpec.uri)) files else streams
        source = chosen
        return chosen.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(source).read(buffer, offset, length)

    override fun getUri(): Uri? = source?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()

    override fun close() {
        val open = source
        source = null
        open?.close()
    }

    companion object {
        /** Whether [address] is one of a file on the device, by its path or by its provider. */
        fun isFile(address: Uri): Boolean =
            Util.isLocalFileUri(address) || address.scheme == ContentResolver.SCHEME_CONTENT

        /** Whether the player reads [song] from a file, once it knows the address of the song. */
        fun isFile(song: MediaItem): Boolean = song.localConfiguration?.uri?.let(::isFile) == true
    }
}
