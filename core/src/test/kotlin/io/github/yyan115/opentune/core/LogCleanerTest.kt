package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogCleanerTest {
    @Test fun removesWhatCouldNameTheListener() {
        val secrets = listOf(
            "someone@example.org",
            "Music/My Mix",
            "secret-folder",
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9",
            "9f8e7d6c5b4a39281706f5e4d3c2b1a0f1e2d3c4",
            "abc123",
            "sessionid=42",
            "1000000001"
        )
        val lines = listOf(
            "Sign-in failed for someone@example.org",
            "open failed: /storage/emulated/0/Music/My Mix/song.flac (No such file)",
            "Cannot write content://com.android.externalstorage.documents/tree/primary%3Asecret-folder/document",
            "401 with Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxIn0.sig",
            "Token 9f8e7d6c5b4a39281706f5e4d3c2b1a0f1e2d3c4 rejected",
            "authorization code=abc123 was refused",
            "GET https://api.tidal.com/v1/users/1000000001/favorites?sessionid=42 returned 500"
        ).map(LogCleaner::clean)
        lines.forEach { line ->
            secrets.forEach { assertFalse("$it stayed in: $line", line.contains(it)) }
        }
        assertEquals("GET https://api.tidal.com returned 500", lines.last())
    }

    @Test fun aNameWithQuotesSpacesAndBracketsLeavesNothingBehind() {
        listOf(
            "/storage/emulated/0/Music/Anna's songs/Song (Remix): part 2.flac",
            "open failed for file:///sdcard/My Music/Track's.flac",
            "/data/user/0/io.github.yyan115.opentune/files/downloads/abc.part: open failed: ENOSPC (No space left on device)"
        )
            .map(LogCleaner::clean).forEach { line ->
                listOf("Anna", "Song", "Remix", "part 2", "Track", "downloads").forEach {
                    assertFalse("$it stayed in: $line", line.contains(it))
                }
            }
        assertEquals(
            "<file>: open failed: ENOSPC (No space left on device)",
            LogCleaner.clean(
                "/data/user/0/app/files/a b.part: open failed: ENOSPC (No space left on device)"
            )
        )
    }

    /**
     * The forms in which the storage of Android names a file by its place on a volume, and a value
     * that a JSON reader quotes.
     */
    @Test fun theNamesInMessagesOfTheStorageAndOfJsonAreRemoved() {
        val lines = listOf(
            "java.io.FileNotFoundException (Missing file for primary:Music/Secret Folder/The Artist - The Title.flac at /storage/emulated/0/Music/Secret Folder/The Artist - The Title.flac)",
            "java.io.FileNotFoundException (Failed to determine if primary:Secret Folder/The Title.flac is child of primary:Secret Folder: java.io.FileNotFoundException)",
            "java.lang.IllegalStateException (No such document 1A2B-3C4D:Secret Folder/The Title.flac)",
            "java.io.IOException (home:The Artist - The Title.flac could not be created)",
            "java.io.FileNotFoundException (raw:/storage/emulated/0/Download/The Title.flac)",
            "org.json.JSONException (Value {\"userId\":1000000001,\"countryCode\":\"ZZ\"} at session of type org.json.JSONObject cannot be converted to String)",
            "org.json.JSONException (Value The Title of type java.lang.String cannot be converted to JSONObject)"
        ).map(LogCleaner::clean)
        lines.forEach { line ->
            listOf("Secret", "Artist", "Title", "1000000001", "ZZ").forEach {
                assertFalse("$it stayed in: $line", line.contains(it))
            }
        }
        assertEquals(
            "org.json.JSONException (Value <removed> of type java.lang.String cannot be converted to JSONObject)",
            lines.last()
        )
    }

    @Test fun keepsWhatExplainsAFault() {
        listOf(
            "java.lang.IllegalStateException at io.github.yyan115.opentune.playback.PlaybackService.onCreate(PlaybackService.kt:120)",
            "FLAC 24 bit 96000 Hz, TIDAL, bit-perfect",
            "No progress for 5 s, output restarted",
            "ERROR_CODE_AUDIO_TRACK_INIT_FAILED",
            "InvalidResponseCodeException (Response code: 404)",
            "status code 503 from the server",
            // The paths of two pages look like a folder and a volume of Android.
            "GET /v1/pages/data/{id} answered 200 in 12 ms",
            "page load failed: pages/home: java.io.IOException (Connection reset)"
        )
            .forEach { assertEquals(it, LogCleaner.clean(it)) }
    }

    @Test fun aPathThatEndsInTokenKeepsTheWordsAfterIt() {
        assertEquals(
            "POST /v1/oauth2/token answered 200 in 12 ms",
            LogCleaner.clean("POST /v1/oauth2/token answered 200 in 12 ms")
        )
        assertEquals(
            "refresh_token=<removed> and Bearer <removed>",
            LogCleaner.clean("refresh_token=abc123 and Bearer xyz")
        )
        assertEquals(
            "A code of digits that is longer than a status is removed",
            "code=<removed>",
            LogCleaner.clean("code=4041")
        )
    }
}
