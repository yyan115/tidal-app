package io.github.yyan115.opentune.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * What a part of a file belongs to: the quality that the service sent and the length of the whole
 * file.
 */
data class PartInfo(val quality: String, val length: Long)

/**
 * Fetches a file into [part], and goes on where an earlier try stopped. The rest of a part that
 * belongs to the same quality is asked for with a range. A part that holds the whole file ends the
 * fetch without more bytes. A server that answers with the whole file, or with a range that does
 * not fit the part, makes the file start over.
 */
class RangedDownload(
    private val http: OkHttpClient,
    private val limit: Long = 2L * 1024 * 1024 * 1024
) {
    /**
     * Fetches [url] into [part]. [earlier] describes the part that is there, or is null. [describe]
     * keeps what the part belongs to, [note] hears how the fetch began, [stopped] ends it with an
     * [InterruptedIOException], and [progress] hears the bytes that the part holds and the length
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
        var have = if (earlier != null && earlier.quality == quality && part.exists()) {
            part.length()
        } else {
            0L
        }
        // A part that stays is written over from its start.
        val _ = have > 0L || part.delete()
        var answer = open(url, have)
        val misfit = have > 0 &&
            (answer.code == 416 || (answer.code == 206 && !fitsPart(answer, have, earlier)))
        if (misfit) {
            // The range starts at or after the end of the file on the server (416), or the answer
            // is a part of a file that is not the one of the earlier part (206). Neither holds the
            // whole file, so the file is asked for again without a range.
            val code = answer.code
            val range = answer.use { it.header("Content-Range") }
            if (code == 416 && earlier != null && holdsWholeFile(range, have, earlier)) {
                note("download complete: the earlier part holds all ${have / 1024} KB")
                progress(have, have)
                return have
            }
            note(
                "download restarted: server sent $code${range?.let { ", $it" }.orEmpty()} " +
                    "for the earlier part"
            )
            have = 0
            val _ = part.delete()
            answer = open(url, 0)
        }
        answer.use { response ->
            if (!response.isSuccessful) throw failed(response)
            requireSong(response)
            val range = response.header("Content-Range")
            val total = if (have > 0 && fitsPart(response, have, earlier)) {
                earlier!!.length
            } else {
                if (have > 0) {
                    note(
                        "download restarted: server sent ${response.code}${range?.let {
                            ", $it"
                        }.orEmpty()} for the earlier part"
                    )
                }
                have = 0
                val _ = part.delete()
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
            if (written == 0L || (total > 0 && written != total)) {
                throw IOException("The download was interrupted.")
            }
            return if (total > 0) total else written
        }
    }

    /**
     * A network that asks for a login answers with a page and the status 200, which is no song. A
     * type that a page has stops the fetch before it writes or deletes anything, and the part of
     * an earlier try stays. A song of any other type, or of none, passes.
     */
    private fun requireSong(response: Response) {
        val type = response.header("Content-Type").orEmpty()
        if (isPage(type)) {
            throw IOException("The server sent a page of the type $type and not the song.")
        }
    }

    private fun failed(response: Response) = BusyServerException(
        "The audio download failed (HTTP ${response.code}).",
        RetryAfter.millis(response.headers)
    )

    /** Whether [response] is the rest of the file of the part: it starts where the part ends. */
    private fun fitsPart(response: Response, have: Long, earlier: PartInfo?): Boolean {
        val range = response.header("Content-Range")
        return response.code == 206 &&
            range?.substringAfter("bytes ")?.substringBefore('-')?.toLongOrNull() == have &&
            range.substringAfter('/').toLongOrNull() == earlier?.length
    }

    private fun open(url: String, from: Long) = http.newCall(
        Request.Builder().url(url).apply {
            if (from > 0) header("Range", "bytes=$from-")
        }.build()
    ).execute()

    /**
     * Whether the part is the whole file. That is so when three lengths agree: the length that the
     * first try was told, the length of the part, and the length that the server gives now for the
     * file in the Content-Range of its 416 answer ("bytes *\/length"). When one is missing or
     * differs, the file has changed or the part is not what it was, and a part of unknown standing
     * is never kept.
     */
    private fun holdsWholeFile(contentRange: String?, have: Long, earlier: PartInfo): Boolean =
        earlier.length == have &&
            contentRange?.trim()?.removePrefix("bytes */")?.toLongOrNull() == have

    companion object {
        /** The parts of the content type of a page, such as the login page of a network. */
        private val PAGE_TYPES = listOf("text", "html", "xml", "json")

        /** Whether an answer with the content type [type] is a page and no audio. */
        fun isPage(type: String): Boolean = type.lowercase().let { name ->
            PAGE_TYPES.any { it in name }
        }
    }
}
