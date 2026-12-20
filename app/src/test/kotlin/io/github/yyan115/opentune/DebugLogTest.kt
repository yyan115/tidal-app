package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.RequestLog
import io.github.yyan115.opentune.data.SettingsLog
import okhttp3.HttpUrl.Companion.toHttpUrl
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
            (2_000 - kept.size until 2_000).map {
                "Line $it"
            },
            kept.map { it.text }
        )
    }

    @Test fun keepsItsLinesWhenTheAppStartsAgain() {
        log().apply {
            add(Category.APP, "Before")
            entries()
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
                "https://api.tidal.com/v1/users/12345678/favorites?token=abcdef was reset for anna@example.org"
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
        log.add(Category.AUDIO, "Device 4C:87:5D:0A:11:F2 left, countryCode=SG")
        log.crash(
            IllegalStateException("content://media/external/audio/media/42 is gone\nsecond line")
        )
        log.entries()
        val text = file.readText()
        listOf(
            "Anna", "Track.flac", "12345678", "abcdef", "anna@example.org", "media/42", "104.18",
            "192.168", "2606:4700", "6812", "4C:87", "SG"
        ).forEach {
            assertFalse("$it is in the file: $text", text.contains(it))
        }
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
            hidden.map {
                it.substring(20)
            }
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
            "https://api.tidal.com/v1/users/183456789/favorites/tracks" +
                "?countryCode=SG&query=secret"
            ).toHttpUrl()
        assertEquals("/v1/users/{id}/favorites/tracks", RequestLog.shape(url))
        assertEquals(
            "/v1/playlists/{id}/items",
            RequestLog.shape(
                (
                    "https://api.tidal.com/v1/playlists/36ea71a8-445e-41a4-82ab-6628c581535d" +
                        "/items"
                    ).toHttpUrl()
            )
        )
        assertEquals(
            "/v1/mixes/{id}/items",
            RequestLog.shape(
                "https://api.tidal.com/v1/mixes/0016c4a8a6d8a0a1b5bd90b1d2f0a1/items".toHttpUrl()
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
}
