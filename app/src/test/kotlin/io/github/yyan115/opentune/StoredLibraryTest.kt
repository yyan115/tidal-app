package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.MadeUp
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.wellFormed
import io.github.yyan115.opentune.data.BackupException
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.Settings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The backup file and the list of waiting downloads: what goes in comes out. The content is made
 * up from the seed of the run. The library keeps a track as the text that [wellFormed] gives, so a
 * track is expected in that form.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StoredLibraryTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun tracks(random: Random, count: Int, first: Int) =
        List(count) { MadeUp.track(random, first + it) }

    // The backup

    private fun backupOf(): ByteArray = ByteArrayOutputStream().also {
        BackupManager(app).write(it)
    }.toByteArray()

    @IgnorableReturnValue
    private fun restore(bytes: ByteArray) =
        BackupManager(app).restore { ByteArrayInputStream(bytes) }

    private fun wipe() {
        app.library.playlists().forEach { app.library.deletePlaylist(it.id) }
        app.library.writableDatabase.delete("plays", null, null)
        app.library.writableDatabase.delete("tracks", null, null)
        app.settings.update { Settings() }
    }

    private fun playlistsOf(library: LibraryStore) = library.playlists().associate {
        it.title to library.playlistTracks(it.id)
    }

    private fun signed(track: Track, sign: String) =
        track.copy(title = sign, artist = sign, album = sign)

    /** What a backup keeps of a track: not the file and not the quality of this device. */
    private fun kept(track: Track) = track.copy(localUri = null, quality = null)

    private fun kept(play: LibraryStore.PlayEntry) = play.copy(track = kept(play.track))

    private fun backedUp(settings: Settings) = settings.copy(
        offline = false,
        welcomeDone = false,
        setupPending = false,
        setupShown = false,
        downloadFolder = ""
    )

    @Test fun anEmptyLibraryAndDefaultSettingsComeBackFromABackup() {
        val bytes = backupOf()
        val head = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals("opentune-backup", head.getString("format"))
        wipe()
        val summary = restore(bytes)
        assertEquals(0, summary.playlists)
        assertEquals(0, summary.plays)
        assertEquals(Settings(), app.settings.state.value)
        assertTrue(app.library.playlists().isEmpty())
    }

    @Test fun playlistsPlaysAndSettingsComeBackFromABackup() {
        val random = Random(MadeUp.seed)
        val titles =
            listOf("Night walk", "  spaces around  ", "Mixed \uD83C\uDFB5 emoji", "x".repeat(300))
        val sizes = listOf(0, 1, 2, 40)
        var next = 1
        val expected = linkedMapOf<String, List<Track>>()
        for ((place, title) in titles.withIndex()) {
            val list = tracks(random, sizes[place], next)
            next += list.size
            val playlist = app.library.createPlaylist("$title #$place")
            list.forEach { app.library.addToPlaylist(playlist.id, it) }
            expected[("$title #$place").trim().wellFormed()] = list.map(::kept)
        }
        val plays = tracks(random, 300, 100_000).mapIndexed { number, track ->
            LibraryStore.PlayEntry(track, 1_700_000_000_000L + number, number * 1_000L)
        }
        val _ = app.library.importPlays(plays)
        val settings = Settings(
            quality = AudioQuality.entries.random(random),
            equalizer = true,
            equalizerLevels = listOf(Int.MIN_VALUE, 0, Int.MAX_VALUE),
            equalizerCustom = listOf(-5, 5),
            avoidRepeatMinutes = 525_600,
            scrobbleServer = "https://example.org/listen"
        )
        app.settings.update { settings }
        val bytes = backupOf()
        wipe()
        val summary = restore(bytes)
        assertEquals(expected.size, summary.playlists)
        assertEquals(plays.size, summary.plays)
        assertEquals(expected, playlistsOf(app.library))
        assertEquals(plays.map(::kept), app.library.exportPlays())
        assertEquals(backedUp(settings), app.settings.state.value)
    }

    @Test fun aHistoryOfEverySizeAroundAPageComesBackFromABackup() {
        val random = Random(MadeUp.seed)
        for (count in listOf(1, 499, 500, 501, 10_000)) {
            wipe()
            val plays = tracks(random, count, 1).map {
                LibraryStore.PlayEntry(it, 1_000L + it.id.toLong(), 5L)
            }
            val _ = app.library.importPlays(plays)
            val bytes = backupOf()
            wipe()
            assertEquals("$count plays", count, restore(bytes).plays)
            assertEquals("$count plays", plays.map(::kept), app.library.exportPlays())
        }
    }

    private val fields = listOf<Pair<String, (Track) -> Any?>>(
        "title" to Track::title, "artist" to Track::artist, "album" to Track::album,
        "albumId" to Track::albumId, "artwork" to Track::artwork,
        "durationMs" to Track::durationMs, "explicit" to Track::explicit,
        "addedAt" to Track::addedAt, "artistId" to Track::artistId,
        "trackNumber" to Track::trackNumber, "discNumber" to Track::discNumber,
        "albumArtist" to Track::albumArtist, "replayGain" to Track::replayGain,
        "peak" to Track::peak, "tags" to Track::tags, "ai" to Track::ai
    )

    private fun show(value: Any?): String = when (value) {
        is String -> value.take(40).map { it.code }.toString()
        is List<*> -> value.map(::show).toString()
        else -> "$value"
    }

    /** The fields of [actual] that differ from [expected], each with its signs as numbers. */
    private fun differences(expected: Track, actual: Track) = fields
        .filter { it.second(expected) != it.second(actual) }
        .map { "${it.first}: ${show(it.second(expected))} came back as ${show(it.second(actual))}" }

    @Test fun everySignComesBackInThePlaylistsAndTracksOfABackup() {
        val random = Random(MadeUp.seed)
        val signs = MadeUp.signs.filter { it.second.isNotBlank() && Char(0) !in it.second }
        val problems = mutableListOf<String>()
        for ((place, entry) in signs.withIndex()) {
            val (name, sign) = entry
            wipe()
            val track = signed(MadeUp.track(random, place + 1), sign)
            // A mark of byte order at the very start of a name is not read back from the database
            // of the tests, so a word stands before each sign.
            val title = "Mix $sign".trim().wellFormed()
            val playlist = app.library.createPlaylist("Mix $sign")
            app.library.addToPlaylist(playlist.id, track)
            val held = app.library.playlists().map { it.title }
            if (held != listOf(title)) problems += "$name: the library holds ${held.map(::show)}"
            val bytes = backupOf()
            wipe()
            restore(bytes)
            val restored = playlistsOf(app.library)
            if (restored.keys.map(::show) != listOf(show(title))) {
                problems += "$name: the playlists are ${restored.keys.map(::show)}"
            } else {
                val back = restored.getValue(title).single()
                differences(kept(track), back).forEach { problems += "$name: $it" }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    private fun crafted(settings: String = "{}", version: Int = 1) = (
        """{"format":"opentune-backup","version":$version,"settings":$settings,""" +
            """"playlists":[],"plays":[]}"""
        ).toByteArray()

    @Test fun aBackupOfVersionOneIsReadAndAnyOtherIsRefused() {
        for (version in listOf(Int.MIN_VALUE, -1, 0, 1, 2, Int.MAX_VALUE)) {
            if (version == 1) {
                restore(crafted())
            } else {
                val error = assertThrows(BackupException::class.java) {
                    restore(crafted(version = version))
                }
                assertEquals("version $version", Problem.BACKUP_TOO_NEW, error.problem)
            }
        }
    }

    @Test fun aBackupNestsEightLevelsDeepAtMost() {
        for (levels in listOf(0, 1, 8, 9)) {
            val nested = "[".repeat(levels) + "]".repeat(levels)
            val bytes = crafted(if (levels == 0) "{}" else """{"x":$nested}""")
            if (levels <= 8) {
                restore(bytes)
            } else {
                assertThrows("$levels levels", JSONException::class.java) { restore(bytes) }
            }
        }
    }

    @Test fun anAvoidRepeatWindowOfABackupIsHeldBetweenZeroAndAYear() {
        val windows = mapOf(
            Int.MIN_VALUE to 0,
            -1 to 0,
            0 to 0,
            1 to 1,
            525_600 to 525_600,
            525_601 to 525_600,
            Int.MAX_VALUE to 525_600
        )
        for ((given, held) in windows) {
            wipe()
            restore(crafted("""{"avoidRepeatMinutes":$given}"""))
            assertEquals("$given", held, app.settings.state.value.avoidRepeatMinutes)
        }
        for ((hours, held) in mapOf(0 to 0, 1 to 60, 8_760 to 525_600, 8_761 to 525_600)) {
            wipe()
            restore(crafted("""{"avoidRepeatHours":$hours}"""))
            assertEquals("$hours h", held, app.settings.state.value.avoidRepeatMinutes)
        }
    }

    // The waiting downloads

    private fun downloads(random: Random, count: Int): List<Download> {
        val codes = listOf("STORAGE_FULL", "HTTP_503", "")
        return tracks(random, count, 1).mapIndexed { number, track ->
            val failed = number % 7 == 3
            Download(track, failed, if (failed) codes.random(random) else null)
        }
    }

    @Test fun theWaitingDownloadsComeBackInOrderForEverySizeAroundAChunk() {
        val random = Random(MadeUp.seed)
        for (count in listOf(0, 1, 2, 499, 500, 501, 1_000, 1_001, 10_000)) {
            val list = DownloadList(LibraryStore(app, "downloads-$count.db"))
            val queued = downloads(random, count)
            assertEquals("$count queued", count, list.add(queued))
            assertEquals("$count", queued, list.rows(0, count + 1))
            assertEquals(queued.count { !it.failed }, list.waiting())
            assertEquals(queued.count { it.failed }, list.failed())
            assertEquals(queued.firstOrNull { !it.failed }, list.next())
        }
    }

    @Test fun theReasonOfAQueueThatStandsStillIsFoundWhereverItIs() {
        val list = DownloadList(LibraryStore(app, "downloads-held.db"))
        val queued = downloads(Random(MadeUp.seed), 1_001)
        val _ = list.add(queued)
        val waiting = queued.filter { !it.failed }
        assertFalse(list.held())
        for (place in listOf(0, 1, waiting.size / 2, waiting.size - 1)) {
            val song = waiting[place].track
            list.hold(song.id, "reason $place")
            assertTrue("$place", list.held())
            assertEquals(Download(song, error = "reason $place"), list.stalled())
            assertEquals(
                "One download has the reason",
                listOf(Download(song, error = "reason $place")),
                list.rows(0, queued.size).filter { !it.failed && it.error != null }
            )
            val before = list.changes.value
            list.hold(song.id, "reason $place")
            assertEquals("The same reason changes nothing", before, list.changes.value)
        }
        list.release()
        assertFalse(list.held())
        assertEquals("A queue that goes on", null, list.stalled())
        assertEquals("The failed ones keep their reasons", queued, list.rows(0, queued.size))
    }

    @Test fun theDownloadsThatWereNotAskedAreFoundFromBothEndsUntilTheQueueGoesOn() {
        val list = DownloadList(LibraryStore(app, "downloads-asked.db"))
        val queued = downloads(Random(MadeUp.seed), 1_301)
        val _ = list.add(queued)
        val waiting = queued.filter { !it.failed }.map { it.track.id }.toMutableList()
        val asked = mutableListOf<String>()
        while (waiting.isNotEmpty()) {
            for (last in listOf(false, true)) {
                val next = if (last) waiting.lastOrNull() else waiting.firstOrNull()
                assertEquals(next, list.unasked(last)?.track?.id)
                if (next != null && waiting.remove(next)) asked += next
                next?.let(list::noteAsked)
            }
        }
        assertEquals(asked.size, list.asked())
        assertFalse("A note is no reason", list.held())
        assertEquals("No row shows a note", queued, list.rows(0, queued.size))
        // The songs have their turn again in the order in which they were asked, round after round.
        for (number in 0 until 2 * asked.size + 5) {
            val turn = asked[number % asked.size]
            val before = setOf(asked[(number + asked.size - 1) % asked.size])
            assertEquals("Turn $number", turn, list.askedLongestAgo(before)?.track?.id)
            list.noteAsked(turn)
        }
        // The reason moves on, and the song that had it was asked all the same.
        list.hold(asked[0], "refused")
        list.hold(asked[1], "refused")
        assertEquals(asked.size, list.asked())
        assertEquals("The reason is no note", asked[5], list.askedLongestAgo(emptySet())?.track?.id)
        assertNull(list.unasked(last = false))
        // The listener asks for more songs than one step takes, and the rest stays as it is.
        list.askAgain(asked.take(600) + queued.filter { it.failed }.map { it.track.id })
        assertEquals(asked.size - 600, list.asked())
        assertFalse(list.held())
        assertTrue(list.unasked(last = true)?.track?.id in asked.take(600))
        list.release()
        assertEquals(0, list.asked())
        assertEquals("The failed ones keep their reasons", queued, list.rows(0, queued.size))
    }

    @Test fun theNextDownloadLeavesOutTheOnesThatWereAsked() {
        val list = DownloadList(LibraryStore(app, "downloads-next.db"))
        val queued = downloads(Random(MadeUp.seed), 12)
        val _ = list.add(queued)
        val waiting = queued.filter { !it.failed }
        for (asked in listOf(0, 1, 2, waiting.size)) {
            val except = waiting.take(asked).map { it.track.id }
            assertEquals("$asked asked", waiting.drop(asked).firstOrNull(), list.next(except))
        }
    }

    @Test fun aPageOfTheWaitingDownloadsIsTheSliceOfTheQueue() {
        val queued = downloads(Random(MadeUp.seed), 12)
        val list = DownloadList(LibraryStore(app, "downloads-pages.db"))
        val _ = list.add(queued)
        for (limit in listOf(0, 1, 5, 12, 13)) {
            for (offset in listOf(0, 1, 11, 12, 13)) {
                assertEquals(
                    "$limit from $offset",
                    queued.drop(offset).take(limit),
                    list.rows(offset, limit)
                )
            }
        }
    }

    @Test fun everySignComesBackInAWaitingDownload() {
        val list = DownloadList(LibraryStore(app, "downloads-signs.db"))
        val random = Random(MadeUp.seed)
        val queued = MadeUp.signs.mapIndexed { place, (_, sign) ->
            Download(signed(MadeUp.track(random, place + 1), sign))
        }
        val _ = list.add(queued)
        assertEquals(queued, list.rows(0, queued.size))
    }
}
