package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogCleanerTest {
    @Test fun removesWhatCouldNameTheListener() {
        val secrets = listOf("someone@example.org", "Music/My Mix", "secret-folder", "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9", "9f8e7d6c5b4a39281706f5e4d3c2b1a0f1e2d3c4", "abc123", "sessionid=42", "17000000")
        val lines = listOf(
            "Sign-in failed for someone@example.org",
            "open failed: /storage/emulated/0/Music/My Mix/song.flac (No such file)",
            "Cannot write content://com.android.externalstorage.documents/tree/primary%3Asecret-folder/document",
            "401 with Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxIn0.sig",
            "Token 9f8e7d6c5b4a39281706f5e4d3c2b1a0f1e2d3c4 rejected",
            "authorization code=abc123 was refused",
            "GET https://api.tidal.com/v1/users/17000000/favorites?sessionid=42 returned 500",
        ).map(LogCleaner::clean)
        lines.forEach { line -> secrets.forEach { assertFalse("$it stayed in: $line", line.contains(it)) } }
        assertEquals("GET https://api.tidal.com returned 500", lines.last())
    }

    @Test fun aNameWithQuotesSpacesAndBracketsLeavesNothingBehind() {
        listOf("/storage/emulated/0/Music/Anna's songs/Song (Remix): part 2.flac",
            "open failed for file:///sdcard/My Music/Track's.flac", "/data/user/0/io.github.yyan115.opentune/files/downloads/abc.part: open failed: ENOSPC (No space left on device)")
            .map(LogCleaner::clean).forEach { line -> listOf("Anna", "Song", "Remix", "part 2", "Track", "downloads").forEach { assertFalse("$it stayed in: $line", line.contains(it)) } }
        assertEquals("<file>: open failed: ENOSPC (No space left on device)", LogCleaner.clean("/data/user/0/app/files/a b.part: open failed: ENOSPC (No space left on device)"))
    }

    @Test fun keepsWhatExplainsAFault() {
        listOf("java.lang.IllegalStateException at io.github.yyan115.opentune.playback.PlaybackService.onCreate(PlaybackService.kt:120)",
            "FLAC 24 bit 96000 Hz, TIDAL, bit-perfect", "No progress for 5 s, output restarted", "ERROR_CODE_AUDIO_TRACK_INIT_FAILED")
            .forEach { assertEquals(it, LogCleaner.clean(it)) }
    }
}
