package io.github.yyan115.opentune.core

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupFileTest {
    // Fixes: Crash when restoring from a very large file
    @Test fun aFileLargerThanAnyBackupIsTooLarge() {
        assertTrue(BackupFile.tooLarge(BackupFile.MAX_BYTES + 1))
        assertTrue(BackupFile.tooLarge(8L * 1024 * 1024 * 1024))
        assertTrue(BackupFile.tooLarge(Long.MAX_VALUE))
    }

    // Fixes: Crash when restoring from a very large file
    @Test fun aFileThatCanBeABackupIsNotTooLarge() {
        assertFalse(BackupFile.tooLarge(BackupFile.MAX_BYTES))
        assertFalse(BackupFile.tooLarge(0))
        assertFalse(BackupFile.tooLarge(4L * 1024 * 1024))
        // The size of a file that the provider does not tell is -1.
        assertFalse(BackupFile.tooLarge(-1))
    }

    /** A play of a backup, with a song whose texts are as long as those of TIDAL get. */
    private fun longestPlay(): Int {
        val song = Track(
            "123456789",
            "T".repeat(120),
            "A".repeat(100),
            "L".repeat(120),
            "123456789",
            artwork = "https://resources.tidal.com/images/" +
                "0a1b2c3d/4e5f/6a7b/8c9d/0e1f2a3b4c5d/640x640.jpg",
            durationMs = 3_600_000,
            explicit = true,
            quality = "HIRES_LOSSLESS",
            addedAt = Long.MAX_VALUE,
            artistId = "123456789",
            trackNumber = 99,
            discNumber = 9,
            albumArtist = "B".repeat(100),
            replayGain = -12.345678901234,
            peak = 0.999999999999,
            tags = listOf("HIRES_LOSSLESS", "LOSSLESS", "DOLBY_ATMOS", "MQA"),
            ai = true
        )
        val play = JSONObject().put("track", JsonCodec.encodeTrack(song))
            .put("playedAt", Long.MAX_VALUE).put("listenedMs", Long.MAX_VALUE)
        // A comma and a line break separate the plays.
        return play.toString().toByteArray().size + 2
    }

    // Fixes: Crash when restoring from a very large file
    @Test fun aBackupOfAMillionPlaysIsNotTooLarge() {
        assertFalse(BackupFile.tooLarge(1_000_000L * longestPlay()))
    }
}
