package io.github.yyan115.opentune

import android.content.ContentValues
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.ui.DownloadQueueState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A stored entry of the downloads that cannot be read costs one song at most. It stops neither the
 * app nor the queue behind it, and it does not stay to stop them again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadDamagedEntriesTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val list get() = app.downloads.list
    private val manager get() = WorkManager.getInstance(app)
    private val songs = (1..4).map { Track("295000$it", "Entry $it", "Entry Artist") }

    // The jobs of this WorkManager wait for a network that never comes, so none of them runs.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    private fun damage(id: String, text: String) = app.library.writableDatabase.update(
        "download_queue",
        ContentValues().apply { put("payload", text) },
        "track_id=?",
        arrayOf(id)
    ).let { assertEquals(1, it) }

    /** The entry of a song cut at every length, and the other ways in which it can be wrong. */
    private fun damaged(song: Track): List<String> {
        val whole = JsonCodec.storeTrack(song)
        return whole.indices.map(whole::take) + listOf(
            "null",
            "[]",
            "{}",
            "not json",
            """{"id":"1","title":"No artist"}""",
            """{"id":{},"title":[],"artist":null}"""
        )
    }

    // Fixes: App closing at every start after one entry of the download queue was damaged
    // Fixes the kind (table): App closing at every start after one entry of the download queue was damaged
    @Test fun aDamagedEntryFailsAndTheOnesBehindItGoOn() {
        for (text in damaged(songs[0])) {
            list.removeWaiting()
            list.removeFailed()
            val _ = list.add(songs.map { Download(it) })
            damage(songs[0].id, text)
            assertEquals("After '$text'", songs[1], list.next()?.track)
            val rows = list.rows(0, 10)
            assertEquals(
                "Each row is there: '$text'",
                songs.map {
                    it.id
                },
                rows.map { it.track.id }
            )
            assertEquals("'$text'", listOf(true, false, false, false), rows.map { it.failed })
            assertEquals("Download failed", app.downloadErrorText(rows[0].error))
            assertEquals("'$text'", 3 to 1, list.waiting() to list.failed())
            // The screens read the queue in this way.
            assertEquals(songs[1], DownloadQueueState.of(list, 0).first?.track)
        }
    }

    @Test fun aSongThatTheLibraryKnowsIsDownloadedAllTheSame() {
        app.library.save(songs[0])
        for (text in damaged(songs[0]).filterIndexed { index, _ -> index % 5 == 0 }) {
            list.removeWaiting()
            val _ = list.add(songs.map { Download(it) })
            damage(songs[0].id, text)
            assertEquals("'$text'", Download(app.library.get(songs[0].id)!!), list.next())
            assertEquals("'$text'", 0, list.failed())
        }
    }

    @Test fun aQueueOfDamagedEntriesAloneEndsAndIsWrittenOnceForEachEntry() {
        val many = (1..1_500).map { songs[0].copy(id = "${2_960_000 + it}") }
        val _ = list.add(many.map { Download(it) })
        app.library.writableDatabase.execSQL("UPDATE download_queue SET payload='{'")
        val from = System.currentTimeMillis()
        repeat(2) {
            assertEquals(null, list.next())
            assertEquals(many.size, list.failed())
        }
        val lines = app.debugLog.entries().count {
            it.at >= from && it.text.startsWith(Fault.LIBRARY_UNREADABLE.text)
        }
        assertEquals(many.size, lines)
    }

    // Fixes: App closing at every start after one entry of the download queue was damaged
    @Test fun theAppStartsWithADamagedEntryAndTheSongBehindItHasAJob() {
        val crashes = mutableListOf<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> crashes += error }
        try {
            DownloadStage(segments = true, picked = false, renames = true).use { stage ->
                val _ = stage.app.downloads.list.add(songs.map { Download(it) })
                stage.app.library.writableDatabase.execSQL(
                    "UPDATE download_queue SET payload='{' WHERE track_id='${songs[0].id}'"
                )
                stage.app.downloads.start()
                val end = System.currentTimeMillis() + 10_000
                while (jobs() == 0 && crashes.isEmpty() && System.currentTimeMillis() < end) {
                    Thread.sleep(5)
                }
                assertEquals("The app closed", emptyList<Throwable>(), crashes)
                assertEquals(1, jobs())
                stage.run()
                assertTrue(songs.drop(1).all { stage.app.library.get(it.id)?.onDevice == true })
                assertEquals(1, stage.app.downloads.list.failed())
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    private fun jobs() = manager.getWorkInfosForUniqueWork(Downloads.WORK).get().count {
        !it.state.isFinished
    }

    private fun recordOf(stage: DownloadStage) = stage.app.sources.offlineFile(stage.song.id)

    /** A song whose first segments have arrived when Android stops the job. */
    private fun begin(stage: DownloadStage) {
        stage.clear()
        stage.queue()
        stage.run { if (stage.places[it] == "a request for seg2.m4s") stage.stopByAndroid() }
        assertTrue("Segments are kept", stage.app.sources.cache.keys.isNotEmpty())
    }

    // Fixes: Song that can never be downloaded after the phone lost its power at the start of its download
    // Fixes the kind (table): Song that can never be downloaded after the phone lost its power at the start of its download
    @Test fun aSongWhoseRecordIsDamagedStartsOverAndLeavesNothingBehind() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            begin(stage)
            val whole = recordOf(stage).readText()
            val cuts = (0 until whole.length step whole.length / 12).map(whole::take)
            // A record without the fields of the stream is as useless as one that was cut.
            val others = listOf("{}", "null", """{"requested":"HIGH"}""")
            for (text in cuts + others) {
                begin(stage)
                recordOf(stage).writeText(text)
                stage.run()
                val name = "'${text.take(40)}' of ${text.length} signs"
                assertEquals("Failed: $name ${stage.log()}", 0, stage.app.downloads.list.failed())
                assertTrue(name, stage.saved)
                assertEquals(name, emptyList<String>(), stage.wrong())
            }
        }

    @Test fun aCancelRemovesADamagedRecordWithItsSegmentsAndNoOther() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            begin(stage)
            recordOf(stage).writeText("")
            // Another song waits with segments of its own, which nobody can tell apart from the
            // ones of the damaged record.
            val other = File(recordOf(stage).parentFile, "other.json").apply { writeText("{}") }
            stage.app.downloads.cancel(stage.song.id)
            assertFalse(recordOf(stage).exists())
            assertTrue(
                "What another song can need stays",
                stage.app.sources.cache.keys.isNotEmpty()
            )
            assertTrue(other.delete())
            begin(stage)
            recordOf(stage).writeText("")
            stage.app.downloads.cancel(stage.song.id)
            assertEquals(emptyList<String>(), stage.wrong())
        }

    @Test fun aRecordThatCannotBeWrittenLeavesTheOneBeforeIt() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            begin(stage)
            val sources = stage.app.sources
            val before = recordOf(stage).readText()
            // A folder under the name of the new record makes the write fail.
            assertTrue(sources.unfinishedOfflineFile(stage.song.id).mkdir())
            val stream = sources.readOffline(stage.song.id).copy(quality = "LOW")
            val failure = runCatching { sources.saveOffline(stage.song.id, stream, "LOW") }
            assertTrue("$failure", failure.exceptionOrNull() is java.io.IOException)
            assertEquals(before, recordOf(stage).readText())
        }
}
