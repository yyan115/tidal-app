package io.github.yyan115.opentune.core

import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer

/**
 * The table of faults for the download of a song that TIDAL sends as one file, in a first try and
 * in a try that goes on with a part. The listener is left with a file that is whole, or with a
 * part that is the start of the song and can be gone on with, and never with a cut file that
 * counts as whole.
 */
object DownloadSteps {
    private const val QUALITY = "FLAC 16-bit 44.1 kHz"
    private const val KEPT = 30_000
    private val song = Random(7).nextBytes(60_000)

    /** The answer of a server that honours ranges. */
    private fun serve(request: RecordedRequest): MockResponse {
        val start = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")
            ?.toIntOrNull()
        return if (start == null) {
            MockResponse().setBody(Buffer().write(song))
        } else {
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-${song.size - 1}/${song.size}")
                .setBody(Buffer().write(song.copyOfRange(start, song.size)))
        }
    }

    /** A file is a song or it is a failure, whatever the failure is. */
    private fun expectation(fault: NetworkFault): Expect =
        if (fault == NetworkFault.SLOW_BODY) Expect.Unchanged else Expect.Connection

    private fun download(name: String, kept: Int) = FaultRow(
        name,
        "GET /song.flac",
        ::serve,
        base = ::expectation,
        covers = NetworkFault.entries.toSet() - NetworkFault.NOT_JSON
    ) { wire ->
        val folder = Files.createTempDirectory("download").toFile()
        try {
            val part = File(folder, "song.part")
            var info: PartInfo? = null
            if (kept > 0) {
                part.writeBytes(song.copyOf(kept))
                info = PartInfo(QUALITY, song.size.toLong())
            }
            val outcome = NetworkFaults.attempt {
                RangedDownload(wire.http).fetch(
                    wire.server.url("/song.flac"),
                    part,
                    QUALITY,
                    info,
                    { info = it },
                    {},
                    { false }
                ) { _, _ -> }
            }
            Done(outcome, left(outcome, part, info, kept))
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun left(outcome: Outcome, part: File, info: PartInfo?, kept: Int): String? {
        val bytes = if (part.exists()) part.readBytes() else ByteArray(0)
        return when {
            outcome is Outcome.Returned && !bytes.contentEquals(song) ->
                "counted as whole, but the file holds ${bytes.size} bytes that are not the song"

            outcome is Outcome.Returned -> null

            !bytes.contentEquals(song.copyOf(bytes.size)) -> "the part is not the start of the song"

            bytes.size < kept -> "the part of $kept bytes was cut to ${bytes.size}"

            info != null && info.length != song.size.toLong() ->
                "the part is described with the length ${info.length}"

            else -> null
        }
    }

    val all = listOf(download("first try", 0), download("try that goes on with a part", KEPT))
}
