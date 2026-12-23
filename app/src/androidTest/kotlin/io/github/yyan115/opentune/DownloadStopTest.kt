package io.github.yyan115.opentune

import android.content.ContentUris
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.PartInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadFiles
import io.github.yyan115.opentune.data.PartialDownload
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The last steps of a download, which save the song with its file, record the file and take the
 * song out of the queue, hold together. An error or a stop at any of them leaves the library with
 * the whole song or with nothing of it, and a file that is saved is never removed. The errors come
 * from triggers of the library database, which fail the write of one step, as a full storage does.
 * The stop comes from a trigger that takes long, so that the test reads the library at the step,
 * as the next start of the app would find it. The downloads run in the real WorkManager against a
 * fake TIDAL.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadStopTest {
    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val list get() = app.downloads.list
    private val song = Track("2500101", "Stop One", "Stop Artist")
    private val other = Track("2500102", "Stop Two", "Stop Artist")
    private val audio = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private var before = emptyMap<Long, String>()

    @Before fun serveTheStream() {
        app.settings.update { it.copy(offline = false, downloadOnWifi = false) }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio += mapOf(
            "init.mp4" to segments.initialization,
            "seg1.m4s" to segments.first,
            "seg2.m4s" to segments.second
        )
        before = filesOfTheApp()
    }

    @After fun removeTheProbesAndTheFiles() {
        listOf("probe_record", "probe_queue", "probe_save").forEach {
            app.library.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $it")
        }
        app.library.writableDatabase.execSQL("DROP TABLE IF EXISTS probe_rows")
        listOf(song, other).forEach {
            PartialDownload(app, it.id).drop()
            app.library.get(it.id)?.localUri?.let { uri ->
                val _ = app.downloadFiles.delete(Uri.parse(uri))
            }
        }
        (filesOfTheApp() - before.keys).forEach { (id, _) ->
            app.contentResolver.delete(ContentUris.withAppendedId(audio, id), null, null)
        }
    }

    private fun probe(sql: String) = app.library.writableDatabase.execSQL(sql)

    private fun filesOfTheApp(): Map<Long, String> = app.contentResolver.query(
        audio,
        arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME),
        "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
        arrayOf("${DownloadFiles.FOLDER}/%"),
        null
    )?.use { rows ->
        buildMap { while (rows.moveToNext()) put(rows.getLong(0), rows.getString(1)) }
    }
        .orEmpty()

    private fun until(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError("After $seconds s: $what. ${list.waiting()} wait")
            }
            Thread.sleep(10)
        }
    }

    private fun runIsOver() = list.waiting() == 0 && app.downloads.transfer.value == null

    /** What the library holds of the song, read through a connection of its own. */
    private class Held(val localUri: String?, val records: Int, val queued: Int)

    private fun held(track: Track): Held {
        val database = SQLiteDatabase.openDatabase(
            app.getDatabasePath("library.db").path,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        try {
            fun count(table: String) = database.rawQuery(
                "SELECT COUNT(*) FROM $table WHERE track_id=?",
                arrayOf(track.id)
            ).use {
                it.moveToFirst()
                it.getInt(0)
            }
            val uri = database.rawQuery(
                "SELECT payload FROM tracks WHERE id=?",
                arrayOf(track.id)
            ).use {
                if (it.moveToFirst()) {
                    JsonCodec.decodeTrack(
                        JSONObject(it.getString(0))
                    ).localUri
                } else {
                    null
                }
            }
            return Held(uri, count("download_files"), count("download_queue"))
        } finally {
            database.close()
        }
    }

    /** The song is saved with its file and its record and has left the queue, or none of that. */
    private fun assertWhole(held: Held) {
        val saved = held.localUri != null
        assertEquals(
            "The file is recorded exactly when the song is saved",
            saved,
            held.records == 1
        )
        assertEquals("The song left the queue exactly when it is saved", saved, held.queued == 0)
    }

    private fun assertNoDownloadWithoutItsFile(track: Track) {
        val uri = app.library.get(track.id)?.localUri
        if (uri != null) {
            assertTrue(
                "The library says that the song is downloaded, but its file is gone",
                app.downloadFiles.readable(Uri.parse(uri))
            )
        } else {
            assertEquals("No file is left behind", before.keys, filesOfTheApp().keys)
        }
        assertWhole(held(track))
    }

    // Fixes: Song shown as downloaded without its file after the storage ran full
    @Test fun anErrorWhenTheFileIsRecordedLeavesNoSongWithoutItsFile() {
        probe(
            "CREATE TRIGGER probe_record BEFORE INSERT ON download_files BEGIN " +
                "SELECT RAISE(ABORT, 'probe: database or disk is full'); END"
        )
        app.downloads.add(listOf(song))
        until("the run is over") { runIsOver() }
        assertNoDownloadWithoutItsFile(song)
        assertEquals("The song shows as failed", 1, list.failed())
    }

    // Fixes: Song shown as downloaded without its file after the storage ran full
    @Test fun anErrorWhenTheSongLeavesTheQueueLeavesNoSongWithoutItsFile() {
        probe(
            "CREATE TRIGGER probe_queue BEFORE DELETE ON download_queue BEGIN " +
                "SELECT RAISE(ABORT, 'probe: database or disk is full'); END"
        )
        app.downloads.add(listOf(song))
        until("the run is over") { app.downloads.transfer.value == null && list.failed() == 1 }
        assertNoDownloadWithoutItsFile(song)
    }

    // Fixes: Song shown as downloaded without its file after the storage ran full
    @Test fun anErrorWhenTheSongIsSavedLeavesNoSongWithoutItsFile() {
        probe(
            "CREATE TRIGGER probe_save BEFORE UPDATE ON tracks WHEN NEW.id='${song.id}' BEGIN " +
                "SELECT RAISE(ABORT, 'probe: database or disk is full'); END"
        )
        app.downloads.add(listOf(song))
        until("the run is over") { runIsOver() }
        assertNoDownloadWithoutItsFile(song)
    }

    // Fixes: Downloaded song listed twice after the app was stopped while saving it
    @Test fun aStopWhenTheFileIsRecordedLeavesTheSongWholeOrUntouched() {
        // The record of the file takes about a second, so that the test reads the library while
        // the worker is in it. A stop of the app there leaves what the test reads.
        probe("CREATE TABLE probe_rows (x INTEGER)")
        probe(
            "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM c WHERE x<700) " +
                "INSERT INTO probe_rows SELECT x FROM c"
        )
        probe(
            "CREATE TRIGGER probe_record BEFORE INSERT ON download_files BEGIN " +
                "SELECT count(*) FROM probe_rows a, probe_rows b, probe_rows c; END"
        )
        app.downloads.add(listOf(song))
        until("the worker records the file", seconds = 60) {
            Thread.getAllStackTraces().values.any { trace ->
                trace.any { it.className.endsWith("DownloadWorker") } &&
                    trace.any {
                        it.className.endsWith("LibraryStore") &&
                            it.methodName == "recordDownloadFile"
                    }
            }
        }
        val stopped = held(song)
        until("the run is over", seconds = 60) { runIsOver() }
        assertWhole(stopped)
        assertTrue(
            "The song is saved when nothing stops it",
            app.library.get(song.id)?.onDevice == true
        )
        assertWhole(held(song))
    }

    // Fixes: Parts of a cancelled download left on the device after the app was stopped
    @Test fun theKeptPartsOfASongThatIsNotInTheQueueAreRemovedWhenARunStarts() {
        // What a cancelled song keeps when the app is stopped before its turn ends: a part of the
        // file, its description and its percentage, and no place in the queue.
        val kept = PartialDownload(app, other.id)
        kept.part.writeText("half of a song")
        kept.describePart(PartInfo("LOSSLESS", 1_000))
        PartialDownload.keepProgress(app, other.id, 40)
        app.downloads.add(listOf(song))
        until("the song is saved") { app.library.get(song.id)?.onDevice == true && runIsOver() }
        assertFalse("The part of the cancelled song is gone", kept.part.exists())
        assertFalse(other.id in PartialDownload.kept(app))
    }
}
