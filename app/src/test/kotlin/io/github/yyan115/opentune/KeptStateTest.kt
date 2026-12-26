package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.Cuts
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.PartInfo
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.AppSettings
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.PartialDownload
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.data.UnsavedFiles
import io.github.yyan115.opentune.playback.putQueue
import java.io.File
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What the app keeps comes back after a kill. Each test writes it, builds the objects again over
 * the files, as the next start of the app does, and checks that what comes back is what went in. A
 * kill in the middle of a write leaves a file cut at some length, and what comes back from it is
 * the whole or nothing, never a part. A run of a pull request tries a few lengths, and the full
 * sweep of the night, which sets FAULT_SWEEP to full, tries every length.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class KeptStateTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val application get() = ApplicationProvider.getApplicationContext<Application>()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    // The app looks for waiting downloads on a thread of its own when it starts, and it can see the
    // ones of the test. The jobs of this WorkManager wait for a network that never comes.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    private fun song(number: Int) = Track(
        "30$number",
        "Song $number",
        "Artist",
        "Album",
        durationMs = 1_000L * number,
        addedAt = number.toLong()
    )

    @Test fun everySettingComesBackAsItWentIn() {
        val changed = Settings(
            quality = AudioQuality.HIGH, mobileQuality = AudioQuality.LOW, downloadOnWifi = false,
            offline = true, theme = "light", normalization = "album", equalizer = true,
            equalizerLevels = listOf(100, -200, 300), equalizerCustom = listOf(5, 6),
            equalizerUsesCustom = true, bitPerfect = true, allowAiContent = false,
            downloadSaved = true, downloadPlayed = false, scrobble = true,
            scrobbleServer = "https://listens.example.test", welcomeDone = true, autoplay = false,
            avoidRepeatMinutes = 45, visualizer = true, checkUpdates = false, setupPending = true,
            setupShown = true, downloadFolder = "content://tree/folder"
        )
        val defaults = Settings()
        val same = Settings::class.java.declaredFields.filter {
            !java.lang.reflect.Modifier.isStatic(it.modifiers)
        }.filter {
            it.isAccessible = true
            it.get(changed) == it.get(defaults)
        }.map { it.name }
        // The download of played tracks is off while the download of saved tracks is on.
        assertEquals("These settings keep their default here", listOf("downloadPlayed"), same)
        AppSettings(app).update { changed }
        assertEquals(changed, AppSettings(FreshPreferences.context(application)).state.value)
        val played = Settings(downloadPlayed = true)
        AppSettings(app).update { played }
        assertEquals(played, AppSettings(FreshPreferences.context(application)).state.value)
    }

    private val session = Session("access-token", "refresh-token", 1_800_000_000_000L, "123", "NZ")

    private fun store(context: Context) = SecureSessionStore(context, { key })

    @Test fun theSessionComesBackAsItWentIn() {
        store(app).write(session)
        assertEquals(session, store(FreshPreferences.context(application)).read())
    }

    @Test fun aSessionCutAtAnyLengthComesBackWholeOrNotAtAll() {
        store(app).write(session)
        val whole = FreshPreferences.of(application, "private_session").getString("session", null)!!
        val real = app.getSharedPreferences("private_session", Context.MODE_PRIVATE)
        for (length in Cuts.lengths(whole.length)) {
            real.edit().putString("session", whole.take(length)).commit()
            val back = store(FreshPreferences.context(application)).read()
            assertTrue(
                "cut after $length of ${whole.length} signs",
                back == null || back == session
            )
        }
    }

    private val queue = QueueSnapshot(
        listOf(1, 2, 3).map { JsonCodec.storeTrack(song(it)) },
        listOf(false, true, false),
        1,
        42_000,
        true,
        2
    )
    private val expected = SavedQueue.Restored(
        listOf(1, 2, 3).map(::song),
        queue.manual,
        1,
        42_000,
        true,
        2
    )

    private fun restored(preferences: SharedPreferences) = SavedQueue.read(preferences.all) {
        runCatching { JsonCodec.decodeTracks(it) }.getOrNull()
    }

    @Test fun theSavedQueueComesBackAsItWentIn() {
        app.getSharedPreferences("playback", Context.MODE_PRIVATE).edit().putQueue(queue).commit()
        assertEquals(expected, restored(FreshPreferences.of(application, "playback")))
    }

    @Test fun aFileOfTheQueueCutAtAnyLengthComesBackWholeOrNotAtAll() {
        app.getSharedPreferences("playback", Context.MODE_PRIVATE).edit().putQueue(queue).commit()
        val folder = File(application.dataDir, "shared_prefs")
        val whole = File(folder, "playback.xml").readBytes()
        for (length in Cuts.lengths(whole.size)) {
            File(folder, "playback_cut.xml").writeBytes(whole.copyOf(length))
            val back = restored(FreshPreferences.of(application, "playback_cut"))
            assertTrue("cut after $length of ${whole.size} bytes", back == null || back == expected)
        }
    }

    /** The list of downloads over a library object that has seen no write, as after a kill. */
    private fun again() = DownloadList(LibraryStore(app))

    @Test fun theWaitingDownloadsComeBackInTheirOrderWithTheOnesThatFailed() {
        val list = app.downloads.list
        val _ = list.add((1..5).map { Download(song(it)) })
        list.fail(song(2).id, "save")
        val back = again()
        assertEquals(list.rows(0, 10), back.rows(0, 10))
        assertEquals(4, back.waiting())
        assertEquals(1, back.failed())
        assertEquals(song(1), back.next()?.track)
    }

    @Test fun aLongListThatStopsAtItsSecondPartKeepsTheWholeFirstPart() {
        app.library.writableDatabase.execSQL(
            "CREATE TRIGGER stop BEFORE INSERT ON download_queue " +
                "WHEN (SELECT COUNT(*) FROM download_queue) >= 500 " +
                "BEGIN SELECT RAISE(ABORT, 'the app was killed'); END"
        )
        assertThrows(SQLiteException::class.java) {
            val _ = app.downloads.list.add((1..1_100).map { Download(song(it)) })
        }
        val back = again()
        assertEquals(500, back.waiting())
        assertEquals((1..500).map { song(it).id }, back.rows(0, 600).map { it.track.id })
    }

    @Test fun aSongThatRanWhenTheAppWasKilledWaitsWithItsPart() {
        val running = song(1)
        val _ = app.downloads.list.add(listOf(Download(running)))
        val kept = PartialDownload(app, running.id)
        kept.part.writeText("half of a song")
        kept.describePart(PartInfo("LOSSLESS", 1_000))
        PartialDownload.keepProgress(app, running.id, 40)
        assertEquals(running, again().next()?.track)
        val partial = PartialDownload(app, running.id)
        assertEquals(PartInfo("LOSSLESS", 1_000), partial.partOf())
        assertEquals("half of a song", partial.part.readText())
        assertEquals(40, PartialDownload.progress(application, running.id))
    }

    @Test fun aNoteOfAnUnsavedFileThatWasCutWhileItWasWrittenLeavesTheEarlierNote() {
        val first = UnsavedFiles.Entry("301", "file:///first.flac")
        val second = UnsavedFiles.Entry("302", "file:///second.flac")
        app.downloads.unsaved.add(first)
        // The writer writes the new note under another name and moves it over the old one, so a
        // kill leaves the other name behind, cut.
        val next = "301\tfile:///first.flac\n302\tfile:///second.flac\n"
        for (length in Cuts.lengths(next.length)) {
            File(app.filesDir, "unsaved-download-files.txt.new").writeText(next.take(length))
            assertEquals(listOf(first), UnsavedFiles(app).entries())
        }
        app.downloads.unsaved.add(second)
        assertEquals(listOf(first, second), UnsavedFiles(app).entries())
    }

    @Test fun aRecordOfADownloadThatWasCutWhileItWasWrittenLeavesTheEarlierRecord() {
        val stream = StreamInfo(
            uri = "https://audio.example/a.flac",
            mimeType = "audio/flac",
            codec = "flac",
            quality = "LOSSLESS",
            bitDepth = 16,
            sampleRate = 44_100
        )
        app.sources.saveOffline("301", stream, requested = "LOSSLESS")
        val record = app.sources.offlineFile("301")
        val next = """{"requested":"HIGH","uri":"https://audio.example/b.m4a","mime":"audio/mp4"}"""
        for (length in Cuts.lengths(next.length)) {
            File(record.path + ".tmp").writeText(next.take(length))
            assertEquals(stream, app.sources.readOffline("301"))
            assertEquals("LOSSLESS", app.sources.requestedQuality("301"))
        }
        val later = stream.copy(quality = "HIGH")
        app.sources.saveOffline("301", later, requested = "HIGH")
        assertEquals(later, app.sources.readOffline("301"))
    }

    @Test fun theListensThatWaitComeBackAfterAKill() {
        (1..3).forEach { app.library.queueScrobble(it.toLong(), """{"n":$it}""") }
        app.library.scrobblesSent(listOf(app.library.pendingScrobbles().first().first))
        val back = LibraryStore(app).pendingScrobbles()
        assertEquals(listOf("""{"n":2}""", """{"n":3}"""), back.map { it.second })
        assertEquals(app.library.pendingScrobbles(), back)
    }
}
