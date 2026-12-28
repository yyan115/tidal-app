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

    /** An address as Android writes it. It leaves these signs as they are, and escapes the rest. */
    private fun encoded(name: String) = name.map { sign ->
        if (sign.isLetterOrDigit() || sign in "_-!.~'()*") "$sign" else "%%%02X".format(sign.code)
    }.joinToString("")

    // Fixes: Parts of file names in the debug log
    // Fixes the kind (table): Parts of file names in the debug log
    @Test fun noFormOfANameLeavesAPartOfItBehind() {
        val names = listOf(
            "Don't Look Back",
            "Album (Explicit)",
            "Club (Extended Mix)",
            "First (EP)",
            "Second (E.P.) \"live\"",
            "Notes: part 2",
            "Night (ENDLESS) Day",
            "(EIGHTIES) Hits"
        )
        val documents = "content://com.android.externalstorage.documents/document/primary%3A"
        val forms = listOf<(String) -> String>(
            { "Missing file for primary:$it/Jane.flac at /storage/emulated/0/$it/Jane.flac" },
            { "/storage/emulated/0/$it/Jane.flac: open failed: EIO (I/O error)" },
            { "/storage/1A2B-3C4D/$it/Jane.flac (EIO)" },
            { "file:///sdcard/$it/Jane.flac" },
            { "No access to $documents${encoded("$it/Jane.flac")} for this app" },
            { "'$documents${encoded("$it/Jane.flac")}' cannot be opened" }
        )
        for (name in names) {
            val words = Regex("[A-Za-z]{3,}").findAll(name).map { it.value } + "Jane"
            for (form in forms) {
                val line = LogCleaner.clean(form(name))
                val left = words.filter { it in line }.toList()
                assertEquals("Left of $name in: $line", emptyList<String>(), left)
            }
            val reasons = forms.map { LogCleaner.clean(it(name)) }.filter { "EIO" in it }
            assertEquals(
                "The reason of the failure stays",
                listOf("<file>: open failed: EIO (I/O error)", "<file> (EIO)"),
                reasons
            )
        }
    }

    // Fixes: Name of an own scrobbling server in the debug log
    // Fixes the kind (table): Name of an own scrobbling server in the debug log
    @Test fun onlyTheServicesOfTheAppAreNamed() {
        val forms = listOf<(String) -> String>(
            { "UnknownHostException (Unable to resolve host \"$it\": No address for hostname)" },
            { "java.net.UnknownHostException ($it)" },
            { "java.net.UnknownHostException: $it" },
            { "Failed to connect to $it/203.0.113.7:443" },
            { "failed to connect to $it/203.0.113.7 (port 443) from /192.168.1.5 after 20000ms" },
            { "unexpected end of stream on https://$it/..." },
            { "GET http://$it:8080/1/submit-listens" },
            { "CLEARTEXT communication to $it not permitted by network security policy" },
            {
                "Hostname $it not verified:     certificate: sha256/AAAA=     DN: CN=$it" +
                    "     subjectAltNames: [$it, www.$it]"
            }
        )
        for (host in listOf(
            "music.smith-family.net",
            "smith-nas",
            "SMITH.local",
            "tidal.com.smith"
        )) {
            for (form in forms) {
                val line = LogCleaner.clean(form(host))
                assertFalse(line, line.contains("smith", ignoreCase = true))
                assertEquals(line, 1, Regex("<server>").findAll(line).count())
            }
        }
        for (host in listOf("api.tidal.com", "lgf.audio.tidal.com", "api.listenbrainz.org")) {
            for (form in forms) {
                val line = LogCleaner.clean(form(host))
                assertEquals(line, 1, Regex(Regex.escape(host)).findAll(line).count())
            }
        }
    }
}
