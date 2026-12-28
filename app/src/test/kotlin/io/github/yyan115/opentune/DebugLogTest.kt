package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.RequestLog
import io.github.yyan115.opentune.data.SettingsLog
import java.net.UnknownHostException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebugLogTest {
    @get:Rule val folder = TemporaryFolder()
    private var time = 1_796_700_000_000L
    private val file get() = folder.root.resolve("debug/events.log")
    private fun log(limit: Int = 2 * 1024 * 1024) = DebugLog(file, limit) {
        time += 1_000
        time
    }

    @Test fun keepsTheNewestBytesOnly() {
        val log = log(limit = 10_000)
        repeat(2_000) { log.add(Category.PLAYER, "Line $it") }
        val kept = log.entries()
        assertEquals("Line 1999", kept.last().text)
        assertTrue("The file stays near its limit, not ${file.length()}", file.length() <= 11_000)
        assertTrue("Most of the limit is used, not ${file.length()}", file.length() > 8_000)
        assertEquals(
            "The lines that are kept follow each other",
            (2_000 - kept.size until 2_000).map { "Line $it" },
            kept.map { it.text }
        )
    }

    @Test fun keepsItsLinesWhenTheAppStartsAgain() {
        log().apply {
            add(Category.APP, "Before")
            val _ = entries()
        }
        val again = log()
        again.add(Category.APP, "After")
        assertEquals(listOf("Before", "After"), again.entries().map { it.text })
    }

    @Test fun writesNothingThatCouldNameTheListener() {
        val log = log()
        log.add(Category.APP, "Opened /storage/emulated/0/Music/Anna's songs/Track.flac")
        log.fault(
            Fault.LIBRARY_LOAD_FAILED,
            null,
            java.io.IOException(
                "https://api.tidal.com/v1/users/1000000001/favorites?token=abcdef was reset for anna@example.org"
            )
        )
        log.fault(
            Fault.PAGE_LOAD_FAILED,
            null,
            java.net.ConnectException(
                "Failed to connect to api.tidal.com/104.18.36.20:443 from /192.168.1.5"
            )
        )
        log.fault(
            Fault.PAGE_LOAD_FAILED,
            null,
            java.net.ConnectException(
                "Failed to connect to api.tidal.com/2606:4700:4400::6812:2414%9:443"
            )
        )
        log.add(Category.AUDIO, "Device AA:BB:CC:DD:EE:FF left, countryCode=ZZ")
        log.crash(
            IllegalStateException("content://media/external/audio/media/42 is gone\nsecond line")
        )
        val _ = log.entries()
        val text = file.readText()
        listOf(
            "Anna", "Track.flac", "1000000001", "abcdef", "anna@example.org", "media/42", "104.18",
            "192.168", "2606:4700", "6812", "AA:BB", "ZZ"
        ).forEach { assertFalse("$it is in the file: $text", text.contains(it)) }
        assertTrue(text.contains("java.io.IOException"))
        assertTrue(text.contains("at io.github.yyan115.opentune.DebugLogTest"))
        assertEquals("A line for each entry", 6, text.trim().lines().size)
    }

    @Test fun timesVersionsAndNamesOfDecodersStay() {
        val log = log()
        log.add(
            Category.AUDIO,
            "decoder c2.android.flac.decoder, library 1.11.1, at 12:34:56, 44.1 kHz"
        )
        assertEquals(
            "decoder c2.android.flac.decoder, library 1.11.1, at 12:34:56, 44.1 kHz",
            log.entries().single().text
        )
    }

    @Test fun songsAreNumberedAndNamedOnlyWhenAsked() {
        val log = log()
        val first = DebugLog.song(Track("11", "Code: Red", "An Artist"))
        val second = DebugLog.song(Track("22", "Second", "Other"))
        val file = DebugLog.song(
            Track("local:3", "My holiday recording", "Me", localUri = "content://documents/3")
        )
        log.add(Category.PLAYER, "now playing: chosen", first)
        log.add(Category.DL, "queued", second)
        log.add(Category.PLAYER, "now playing: chosen", first)
        log.add(Category.PLAYER, "now playing: chosen", file)
        val entries = log.entries()
        val hidden = DebugLog.format(entries, names = false).drop(1)
        assertEquals(
            listOf(
                "song #1: now playing: chosen",
                "song #2: queued",
                "song #1: now playing: chosen",
                "song #3 (local file): now playing: chosen"
            ),
            hidden.map { it.substring(20) }
        )
        assertFalse(hidden.joinToString().contains("Red"))
        val shown = DebugLog.format(entries, names = true).drop(1).joinToString("\n")
        assertTrue(shown, shown.contains("song #1 \"Code: Red\" by An Artist"))
        assertTrue(shown, shown.contains("song #2 \"Second\" by Other"))
        assertFalse(
            "The name of a file is never part of the log: $shown",
            shown.contains("holiday")
        )
        assertFalse(this.file.readText().contains("holiday"))
    }

    @Test fun everyLineHasItsTimeAndCategoryInColumnsAndTheDateStandsOnce() {
        val log = log()
        log.add(Category.APP, "First")
        log.add(Category.PLAYER, "Second")
        time += 86_400_000
        log.add(Category.DL, "Next day")
        val lines = DebugLog.format(log.entries(), names = false)
        assertEquals(5, lines.size)
        assertTrue(lines[0].matches(Regex("\\d{4}-\\d\\d-\\d\\d")))
        assertTrue(lines[1], lines[1].matches(Regex("\\d\\d:\\d\\d:\\d\\d\\.\\d{3} APP    First")))
        assertTrue(lines[2], lines[2].matches(Regex("\\d\\d:\\d\\d:\\d\\d\\.\\d{3} PLAYER Second")))
        assertTrue(lines[3].matches(Regex("\\d{4}-\\d\\d-\\d\\d")))
    }

    @Test fun aLineOfAnOlderVersionKeepsItsSongWhereItsWordsNameIt() {
        val log = log()
        log.add(
            Category.PLAYER,
            "now ${DebugLog.SONG}: chosen",
            DebugLog.song(Track("11", "Old", "Artist"))
        )
        assertEquals(
            "now song #1: chosen",
            DebugLog.format(log.entries(), names = false)[1].substring(20)
        )
    }

    @Test fun aFaultIsOneLineWithItsTextItsDetailsAndItsCause() {
        val log = log()
        log.fault(
            Fault.OUTPUT_STALLED,
            "5 s at 0:00.0: 0 frames played in 5 s",
            java.io.IOException("write failed")
        )
        val text = log.entries().single().text
        assertTrue(
            text,
            text.startsWith(
                "output stalled: 5 s at 0:00.0: 0 frames played in 5 s: java.io.IOException (write failed) at "
            )
        )
        assertEquals(Category.ERROR, log.entries().single().category)
    }

    @Test fun aLogThatWasNeverWrittenIsEmpty() {
        assertEquals(emptyList<DebugLog.Entry>(), log().entries())
    }

    @Test fun aRequestKeepsItsPathWithoutIdentifiersAndWithoutParameters() {
        val url = (
            "https://api.tidal.com/v1/users/1000000001/favorites/tracks" +
                "?countryCode=ZZ&query=secret"
            ).toHttpUrl()
        assertEquals("/v1/users/{id}/favorites/tracks", RequestLog.shape(url))
        assertEquals(
            "/v1/playlists/{id}/items",
            RequestLog.shape(
                (
                    "https://api.tidal.com/v1/playlists/80027568-f5ed-4a6c-b32f-f64d8933e4c2" +
                        "/items"
                    ).toHttpUrl()
            )
        )
        assertEquals(
            "/v1/mixes/{id}/items",
            RequestLog.shape(
                "https://api.tidal.com/v1/mixes/000677013868a58ee74f90daf2dfd6/items".toHttpUrl()
            )
        )
        assertEquals(
            "/v1/tracks/{id}/playbackinfopostpaywall",
            RequestLog.shape(
                "https://api.tidal.com/v1/tracks/42/playbackinfopostpaywall".toHttpUrl()
            )
        )
        assertEquals(
            "/v2/my-collection/playlists/folders/create-folder",
            RequestLog.shape(
                (
                    "https://api.tidal.com/v2/my-collection/playlists/folders/create-folder" +
                        "?name=Mine"
                    ).toHttpUrl()
            )
        )
    }

    // Fixes: Name of an own scrobbling server in the debug log
    @Test fun aRequestToAServerOfTheListenerDoesNotNameIt() {
        val address = "https://music.smith-family.net/1/submit-listens"
        val answers = mapOf<String, (Interceptor.Chain) -> Response>(
            "refused" to { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(502).message("Bad gateway").body("".toResponseBody(null)).build()
            },
            "not found" to {
                throw UnknownHostException(
                    "Unable to resolve host \"music.smith-family.net\": No address for hostname"
                )
            },
            "away" to { throw UnknownHostException("music.smith-family.net") }
        )
        for ((name, answer) in answers) {
            val log = log()
            val client = OkHttpClient.Builder().addInterceptor(RequestLog({ log }))
                .addInterceptor { answer(it) }.build()
            val failure = runCatching {
                client.newCall(Request.Builder().url(address).build()).execute().close()
            }.exceptionOrNull()
            failure?.let { log.fault(Fault.SCROBBLE_FAILED, "queued listens not sent", it) }
            val lines = log.entries().map { it.text }
            assertTrue("$name: $lines", lines.isNotEmpty())
            assertFalse("$name: $lines", lines.any { "smith" in it })
            assertTrue("$name: $lines", "<server>" in lines.first())
        }
    }

    @Test fun everyChangedSettingIsOneLineAndPrivateTextsAreNotShown() {
        val before = mapOf<String, Any>(
            "offline" to false,
            "quality" to "LOSSLESS",
            "avoidRepeatMinutes" to 0,
            "downloadFolder" to "",
            "scrobbleServer" to "https://api.listenbrainz.org",
            "theme" to "system"
        )
        val after = mapOf<String, Any>(
            "offline" to true,
            "quality" to "HIGH",
            "avoidRepeatMinutes" to 90,
            "downloadFolder" to "content://tree/primary%3AAnna",
            "scrobbleServer" to "https://anna.example.org",
            "theme" to "system"
        )
        assertEquals(
            listOf(
                "offline: off to on",
                "quality: LOSSLESS to HIGH",
                "avoidRepeatMinutes: 0 to 90",
                "downloadFolder changed",
                "scrobbleServer changed"
            ),
            SettingsLog.changes(before, after)
        )
    }

    private val marker = "ZEBRAMARK"
    private val stored = JsonCodec.storeTrack(
        Track("1", "$marker Song", "Anna Artist", album = "Album $marker", durationMs = 240_000)
    )

    /**
     * Damaged copies of a stored song: cut off at every place, and with a bad character at every
     * place.
     */
    private fun damaged(): List<String> {
        val cut = (0 until stored.length).map { stored.substring(0, it) }
        val broken = stored.indices.step(3).flatMap { at ->
            listOf("#", "\\u12zz", "\"", "{", "]").map { stored.replaceRange(at, at + 1, it) }
        }
        val types = listOf(
            marker,
            "[\"$marker\"]",
            "[$stored]",
            "{\"id\":\"1\",\"title\":{\"x\":\"$marker\"},\"artist\":\"A\"}",
            "{\"id\":\"1\",\"title\":\"$marker\",\"artist\":\"A\",\"tags\":[{\"x\":\"$marker\"}]}",
            "{\"id\":\"1\",\"title\":\"$marker\"}",
            "{\"id\":\"1\",\"title\":\"$marker\" \"artist\":\"A\"}",
            "$stored$marker"
        )
        return cut + broken + types
    }

    /** The forms of the messages of org.json on Android, which quote the text. */
    private fun androidMessages(text: String): List<String> {
        val at = text.length / 2
        return listOf(
            "Value $text of type java.lang.String cannot be converted to JSONObject",
            "Value ${text.take(
                40
            )} at 0 of type java.lang.String cannot be converted to JSONObject",
            "Value [$text] at tags of type org.json.JSONArray cannot be converted to String",
            "Unterminated object at character $at of $text",
            "Unterminated string at character $at of $text",
            "Unterminated array at character $at of $text",
            "Expected ':' after title at character $at of $text",
            "End of input at character $at of $text",
            "Invalid escape sequence: 12zz at character $at of $text",
            "Unterminated escape sequence at character $at of $text",
            "Unterminated comment at character $at of $text"
        )
    }

    /** The messages that the reader of this computer makes, which can be of another form. */
    private fun readMessage(text: String): String? = try {
        val _ = JsonCodec.decodeTrack(JSONObject(text))
        null
    } catch (error: JSONException) {
        error.message
    }

    // The limit of the log keeps every line of a test in the file.
    private fun bigLog() = log(limit = 200 * 1024 * 1024)

    private fun written(log: DebugLog): String {
        val _ = log.entries()
        return file.readText()
    }

    // Fixes: Song title in the debug log for a damaged library entry
    @Test fun noMessageOfAFailureToReadStoredDataReachesTheLog() {
        val log = bigLog()
        val texts = damaged()
        assertTrue("Many damaged texts, not ${texts.size}", texts.size > 300)
        var lines = 0
        for (text in texts) {
            val errors = androidMessages(text).map { JSONException(it) } +
                listOfNotNull(readMessage(text)?.let { JSONException(it) }) +
                // A form that no list of known messages holds, from any kind of exception.
                IllegalStateException("unexpected input near '$text'") +
                java.io.IOException("cannot read: $text") +
                RuntimeException("wrapper", IllegalArgumentException("inner: $text"))
            for (fault in listOf(
                Fault.LIBRARY_UNREADABLE,
                Fault.CACHE_UNREADABLE,
                Fault.QUEUE_UNREADABLE
            )) {
                for (error in errors) {
                    log.fault(fault, "stored song", error)
                    lines++
                }
            }
        }
        val text = written(log)
        assertEquals("A line for each failure", lines, text.trim().lines().size)
        assertTrue("The title is in the log", marker !in text)
        assertTrue("The kind of the failure stays", text.contains("org.json.JSONException"))
        assertTrue(
            "The place of the failure stays",
            text.contains("at io.github.yyan115.opentune.DebugLogTest")
        )
    }

    // Fixes: Song title in the debug log for a damaged library entry
    // Fixes the kind (table): Song title in the debug log for a damaged library entry
    @Test fun noMessageOfAFailureToReadTextReachesTheLogUnderAnyFault() {
        val log = bigLog()
        val texts = damaged().filterIndexed { index, _ -> index % 4 == 0 }
        var lines = 0
        for (text in texts) {
            val reading = androidMessages(text).map { JSONException(it) } + listOf(
                NumberFormatException("For input string: \"$text\""),
                java.text.ParseException("Unparseable date: \"$text\"", 0),
                org.xml.sax.SAXException("Unexpected token near $text"),
                java.net.URISyntaxException(text, "Illegal character in path")
            )
            for (error in reading) {
                // The answer of a server is read in the client, which passes the failure on as the
                // cause.
                val wrapped = ServiceException(
                    502,
                    "TIDAL returned an unreadable response.",
                    Problem.UNREADABLE_RESPONSE,
                    error
                )
                log.fault(Fault.PAGE_LOAD_FAILED, "pages/explore", wrapped)
                log.fault(Fault.SCROBBLE_FAILED, "queued listens not sent", error)
                log.add(
                    DebugLog.Category.APP,
                    "folder name unreadable: ${DebugLog.describe(error)}"
                )
                lines += 3
            }
        }
        val text = written(log)
        assertEquals("A line for each failure", lines, text.trim().lines().size)
        assertTrue("The title is in the log", marker !in text)
        assertTrue("The status of the answer stays", text.contains("ServiceException HTTP 502"))
        assertTrue("The message for the listener stays", text.contains("unreadable response."))
    }

    @Test fun theMessagesOfOtherFailuresStay() {
        val log = bigLog()
        log.fault(
            Fault.PAGE_LOAD_FAILED,
            null,
            java.net.ConnectException("Failed to connect to api.tidal.com")
        )
        log.fault(
            Fault.LIBRARY_WRITE_FAILED,
            "favorite",
            IllegalStateException("database is locked")
        )
        val text = written(log)
        assertTrue(text, text.contains("ConnectException (Failed to connect to api.tidal.com)"))
        assertTrue(text, text.contains("IllegalStateException (database is locked)"))
    }

    @Test fun aFailureOfStoredDataKeepsItsKindsAndItsPlace() {
        val error = RuntimeException("outer $marker", IllegalStateException("inner $marker"))
        val line = DebugLog.faultText(Fault.CACHE_UNREADABLE, "folders", error)
        assertTrue(line, marker !in line)
        assertTrue(
            line,
            line.startsWith(
                "cached data unreadable: folders: java.lang.RuntimeException > java.lang.IllegalStateException at "
            )
        )
    }
}
