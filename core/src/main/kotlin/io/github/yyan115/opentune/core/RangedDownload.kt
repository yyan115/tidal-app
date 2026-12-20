package io.github.yyan115.opentune.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import okhttp3.OkHttpClient
import okhttp3.Request

/** What a part of a file belongs to: the quality that the service sent and the length of the whole file. */
data class PartInfo(val quality: String, val length: Long)

/**
 * Fetches a file into [part], and goes on where an earlier try stopped. The rest of a part that belongs to the same quality is asked for with a
 * range. A server that answers with the whole file, or with a range that does not fit the part, makes the file start over.
 */
class RangedDownload(
    private val http: OkHttpClient,
    private val limit: Long = 2L * 1024 * 1024 *
        1024
) {
    /**
     * Fetches [url] into [part]. [earlier] describes the part that is there, or is null. [describe] keeps what the part belongs to, [note] hears
     * how the fetch began, [stopped] ends it with an [InterruptedIOException], and [progress] hears the bytes that the part holds and the length
     * of the file. Returns the length of the whole file.
     */
    fun fetch(
        url: String,
        part: File,
        quality: String,
        earlier: PartInfo?,
        describe: (PartInfo) -> Unit,
        note: (String) -> Unit,
        stopped: () -> Boolean,
        progress: (Long, Long) -> Unit
    ): Long {
        var have = if (earlier != null && earlier.quality == quality &&
            part.exists()
        ) {
            part.length()
        } else {
            0L
        }
        if (have == 0L) part.delete()
        val request = Request.Builder().url(url).apply {
            if (have >
                0
            ) {
                header("Range", "bytes=$have-")
            }
        }.build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(
                    "The audio download failed (HTTP ${response.code})."
                )
            }
            val range = response.header("Content-Range")
            val fits =
                have > 0 && response.code == 206 &&
                    range?.substringAfter("bytes ")?.substringBefore('-')?.toLongOrNull() == have &&
                    range.substringAfter('/').toLongOrNull() == earlier?.length
            val total = if (fits) {
                earlier!!.length
            } else {
                if (have >
                    0
                ) {
                    note(
                        "download restarted: server sent ${response.code}${range?.let {
                            ", $it"
                        }.orEmpty()} for the earlier part"
                    )
                }
                have = 0
                part.delete()
                response.body.contentLength()
            }
            if (have > 0) note("download resumed at ${have / 1024} KB of ${total / 1024} KB")
            describe(PartInfo(quality, total))
            var written = have
            response.body.byteStream().use { input ->
                FileOutputStream(part, have > 0).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (stopped()) throw InterruptedIOException("Download paused")
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                        check(written <= limit) { "The audio file exceeds the download limit." }
                        progress(written, total)
                    }
                    output.fd.sync()
                }
            }
            if (written == 0L ||
                (total > 0 && written != total)
            ) {
                throw IOException("The download was interrupted.")
            }
            return if (total > 0) total else written
        }
    }
}
