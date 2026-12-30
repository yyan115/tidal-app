package io.github.yyan115.opentune

import android.content.ContentValues
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class BackupTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    @Test fun playlistsHistoryAndSettingsSurviveABackupAndRestore() {
        val title = "Backup check"
        app.library.playlists().filter {
            it.title == title
        }.forEach { app.library.deletePlaylist(it.id) }
        val tidalTrack = Track("424242", "Streamed Song", "Some Artist", "Some Album", "9")
        val localTrack = Track(
            "local:backup-check",
            "Imported",
            "Me",
            localUri = "content://example/imported.flac"
        )
        val playlist = app.library.createPlaylist(title)
        app.library.addToPlaylist(playlist.id, tidalTrack)
        // A file of the listener enters the library through the importer before a playlist.
        app.library.save(localTrack)
        app.library.addToPlaylist(playlist.id, localTrack)
        app.library.recordPlay(tidalTrack, 90_000, 1_700_000_000_000)
        app.settings.update { it.copy(normalization = "album", theme = "ember") }

        val text = BackupManager(app).text()
        assertFalse(
            "The backup must not contain tokens",
            text.contains("access", ignoreCase = true) ||
                text.contains("refresh", ignoreCase = true)
        )

        app.library.deletePlaylist(playlist.id)
        app.settings.update { it.copy(normalization = "off", theme = "gold") }
        val summary = BackupManager(app).restore(text)

        assertTrue(summary.playlists >= 1)
        val restored = app.library.playlists().single { it.title == title }
        assertEquals(listOf("424242", localTrack.id), restored.trackIds)
        assertEquals("album", app.settings.state.value.normalization)
        assertEquals("ember", app.settings.state.value.theme)
        assertEquals(0, BackupManager(app).restore(text).plays)
        assertEquals(1, app.library.playlists().count { it.title == title })
        app.library.deletePlaylist(restored.id)
        app.settings.update { it.copy(normalization = "off", theme = "gold") }
    }

    private fun playCount() = app.library.readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM plays p JOIN tracks t ON t.id=p.track_id",
        null
    ).use {
        it.moveToFirst()
        it.getLong(0)
    }

    /**
     * Runs [work] on another thread and returns the longest time that a read of the library took
     * meanwhile. A screen reads the library on its own thread, so a long wait here is a frozen
     * screen there. A build machine now and then stands still for a second, and every thread with
     * it. A third thread that only sleeps notices that, and its delay is taken off the read.
     */
    private fun longestWaitDuring(work: () -> Unit): Long {
        val done = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val worker = thread {
            try {
                work()
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                done.set(true)
            }
        }
        val delayed = AtomicLong()
        val sleeper = thread {
            while (!done.get()) {
                val start = SystemClock.elapsedRealtime()
                Thread.sleep(5)
                delayed.addAndGet(maxOf(0, SystemClock.elapsedRealtime() - start - STILL_MS))
            }
        }
        var longest = 0L
        while (!done.get()) {
            val before = delayed.get()
            val start = SystemClock.elapsedRealtime()
            val _ = app.library.playlists()
            val took = SystemClock.elapsedRealtime() - start
            // The sleeper adds its delay when it wakes, which is a moment after the read.
            Thread.sleep(5)
            longest = maxOf(longest, took - (delayed.get() - before))
        }
        worker.join()
        sleeper.join()
        failure.get()?.let { throw AssertionError("The backup work failed", it) }
        return longest
    }

    // Fixes: Backup holding only the newest 5,000 plays
    @Test fun everyPlayIsBackedUpAndRestoredWhileTheLibraryStaysFree() {
        val library = app.library
        val last = library.readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(id),0) FROM plays",
            null
        ).use {
            it.moveToFirst()
            it.getLong(0)
        }
        val track = Track("424243", "Long history", "Some Artist", "Some Album", "9")
        library.save(track)
        val plays = 20_000
        val database = library.writableDatabase
        database.beginTransaction()
        try {
            repeat(plays) {
                database.insert(
                    "plays",
                    null,
                    ContentValues().apply {
                        put("track_id", track.id)
                        put("played_at", 1_600_000_000_000L + it)
                        put("listened_ms", 60_000L)
                    }
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        val file = File(app.cacheDir, "long-history-backup.json")
        try {
            val held = playCount()
            val writing = longestWaitDuring { BackupManager(app).writeTo(file) }
            database.delete("plays", "id>?", arrayOf(last.toString()))
            var summary: BackupManager.Summary? = null
            val reading = longestWaitDuring { summary = BackupManager(app).restoreFrom(file) }
            assertEquals("Every play comes back from the backup", held, playCount())
            assertEquals(plays, summary?.plays)
            assertTrue(
                "The library was busy for $writing ms while the backup was written",
                writing < 1_000
            )
            assertTrue(
                "The library was busy for $reading ms while the backup was read",
                reading < 1_000
            )
        } finally {
            file.delete()
            database.delete("plays", "id>?", arrayOf(last.toString()))
        }
    }

    @Test fun aBackupWithIndentsAndItsPartsInAnotherOrderIsRestored() {
        val title = "Indented backup"
        app.library.playlists().filter {
            it.title == title
        }.forEach { app.library.deletePlaylist(it.id) }
        val text = """
            {
              "plays": [
                {
                  "track": {"id": "424244", "title": "Indented", "artist": "Some Artist"},
                  "playedAt": 1500000000001,
                  "listenedMs": 1000
                }
              ],
              "version": 1,
              "playlists": [
                {
                  "title": "$title",
                  "tracks": [{"id": "424244", "title": "Indented", "artist": "Some Artist"}]
                }
              ],
              "format": "opentune-backup"
            }
        """.trimIndent()
        try {
            val summary = BackupManager(app).restore(text)
            assertEquals(1, summary.playlists)
            assertEquals(1, summary.plays)
            assertEquals(
                listOf("424244"),
                app.library.playlists().single { it.title == title }.trackIds
            )
        } finally {
            app.library.playlists().filter {
                it.title == title
            }.forEach { app.library.deletePlaylist(it.id) }
            app.library.writableDatabase.delete("plays", "played_at=?", arrayOf("1500000000001"))
        }
    }

    // Fixes: Songs shown as downloaded after restoring a backup
    @Test fun aBackupHoldsNoAddressOfAFileAndARestoreChangesNoDownload() {
        val title = "Addresses check"
        app.library.playlists().filter {
            it.title == title
        }.forEach { app.library.deletePlaylist(it.id) }
        val address = "content://example/downloads/909001.flac"
        val downloaded = Track("909001", "Downloaded song", "Some Artist", "Album", "9")
            .copy(localUri = address, quality = "LOSSLESS")
        val absent = Track("909002", "Absent song", "Some Artist", "Album", "9")
        val playlist = app.library.createPlaylist(title)
        listOf(downloaded, absent).forEach { app.library.addToPlaylist(playlist.id, it) }
        app.library.recordPlay(downloaded, 90_000, 1_700_000_000_001)
        app.library.recordPlay(absent, 90_000, 1_700_000_000_002)

        val text = BackupManager(app).text()
        assertFalse("A backup holds no address of a file", text.contains("localUri"))
        assertFalse(text.contains("example/downloads"))

        // A backup of an earlier version holds the addresses that its phone had.
        val earlier = JSONObject(text)
        val elsewhere = "content://another.phone/downloads/"
        fun withAddress(track: JSONObject) {
            track.put(
                "localUri",
                elsewhere + track.getString("id")
            ).put("quality", "HIRES_LOSSLESS")
        }
        val playlists = earlier.getJSONArray("playlists")
        for (index in 0 until playlists.length()) {
            val tracks = playlists.getJSONObject(index).getJSONArray("tracks")
            for (position in 0 until tracks.length()) withAddress(tracks.getJSONObject(position))
        }
        val plays = earlier.getJSONArray("plays")
        for (index in 0 until plays.length()) {
            withAddress(plays.getJSONObject(index).getJSONObject("track"))
        }

        app.library.deletePlaylist(playlist.id)
        app.library.writableDatabase.delete("tracks", "id=?", arrayOf(absent.id))
        BackupManager(app).restore(earlier.toString())

        val kept = app.library.get(downloaded.id)!!
        assertEquals("A restore keeps the address of a song that is here", address, kept.localUri)
        assertEquals("LOSSLESS", kept.quality)
        val missing = app.library.get(absent.id)!!
        assertEquals("A restore puts no song on the device", null, missing.localUri)
        assertFalse(missing.onDevice)
        assertEquals(null, missing.quality)
    }

    private fun scrobblingOf(server: String?, enabled: Boolean) =
        JSONObject().put("format", "opentune-backup").put("version", 1).put(
            "settings",
            JSONObject().apply {
                server?.let { put("scrobbleServer", it) }
                put("scrobble", enabled)
            }
        ).toString()

    // Fixes: Scrobbling server taken from a backup without a check
    @Test fun aRestoreNeverTakesTheTokenToAnotherServer() {
        val before = app.settings.state.value
        val token = app.sessions.scrobbleToken()
        val first = "https://first.example"
        try {
            app.sessions.setScrobbleToken("token-of-the-first-server")
            app.settings.update { it.copy(scrobbleServer = first, scrobble = true) }

            // Another way to write the same server changes nothing.
            BackupManager(app).restore(scrobblingOf("https://First.example/", true))
            assertEquals("token-of-the-first-server", app.sessions.scrobbleToken())
            assertTrue(app.settings.state.value.scrobble)

            // A text that is no server address is not taken.
            for (text in listOf("not a server", "ftp://other.example", "null")) {
                BackupManager(app).restore(scrobblingOf(text, true))
                assertEquals(
                    text,
                    first,
                    app.settings.state.value.scrobbleServer.trimEnd('/').lowercase()
                )
                assertEquals("token-of-the-first-server", app.sessions.scrobbleToken())
            }

            // Another server takes the token away, and scrobbling is off until a new token.
            BackupManager(app).restore(scrobblingOf("https://second.example", true))
            assertEquals("https://second.example", app.settings.state.value.scrobbleServer)
            assertEquals(null, app.sessions.scrobbleToken())
            assertFalse(app.settings.state.value.scrobble)

            // Without a token there is nothing to take away. The server of the backup is taken, and
            // scrobbling stays off, because nothing could be sent.
            BackupManager(app).restore(scrobblingOf("https://third.example", true))
            assertEquals("https://third.example", app.settings.state.value.scrobbleServer)
            assertFalse(app.settings.state.value.scrobble)
        } finally {
            app.sessions.setScrobbleToken(token.orEmpty())
            app.settings.update { before }
        }
    }

    @Test fun theSettingsOfPlaybackAndTheEqualizerSurviveABackupAndRestore() {
        val before = app.settings.state.value
        try {
            app.settings.update {
                it.copy(
                    autoplay = false,
                    avoidRepeatMinutes = 2160,
                    visualizer = true,
                    checkUpdates = false,
                    allowAiContent = false,
                    equalizerCustom = listOf(300, -200, 0, 150, 450),
                    equalizerUsesCustom = true
                )
            }
            val text = BackupManager(app).text()
            app.settings.update {
                it.copy(
                    autoplay = true,
                    avoidRepeatMinutes = 0,
                    visualizer = false,
                    checkUpdates = true,
                    allowAiContent = true,
                    equalizerCustom = emptyList(),
                    equalizerUsesCustom = false
                )
            }
            BackupManager(app).restore(text)
            val restored = app.settings.state.value
            assertFalse(
                "The choice not to allow AI content is in the backup",
                restored.allowAiContent
            )
            assertFalse(restored.autoplay)
            assertEquals(36 * 60, restored.avoidRepeatMinutes)
            assertTrue(restored.visualizer)
            assertFalse(restored.checkUpdates)
            assertEquals(listOf(300, -200, 0, 150, 450), restored.equalizerCustom)
            assertTrue(restored.equalizerUsesCustom)
        } finally {
            app.settings.update { before }
        }
    }

    @Test fun aBackupOfAnEarlierVersionLeavesTheNewerSettingsAsTheyAre() {
        val before = app.settings.state.value
        try {
            app.settings.update {
                it.copy(autoplay = false, avoidRepeatMinutes = 360, checkUpdates = false)
            }
            BackupManager(app).restore(
                """{"format":"opentune-backup","version":1,"settings":{"theme":"dark"}}"""
            )
            val restored = app.settings.state.value
            assertFalse(restored.autoplay)
            assertEquals(6 * 60, restored.avoidRepeatMinutes)
            assertFalse(restored.checkUpdates)
        } finally {
            app.settings.update { before }
        }
    }

    @Test fun otherFilesAreRefused() {
        try {
            BackupManager(app).restore("""{"format":"something-else"}""")
            fail()
        } catch (_: IllegalArgumentException) { }
        try {
            BackupManager(app).restore("""{"format":"opentune-backup","version":9}""")
            fail()
        } catch (_: IllegalArgumentException) { }
    }

    private companion object {
        /** A sleep that is late by more than this is one in which the machine stood still. */
        const val STILL_MS = 100L
    }
}
