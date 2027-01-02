package io.github.yyan115.opentune

import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadFiles
import io.github.yyan115.opentune.data.DownloadMigration
import io.github.yyan115.opentune.playback.AudioSources
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A download of an earlier version is a set of FLAC segments in the private cache. The test builds
 * such a download from the FLAC file of the tests, moves it into the download folder and checks the
 * file, the library and the leftovers, and checks that a download that cannot move stays as it was.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadMigrationTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val directory get() = File(app.filesDir, "migration-test")
    private val track = Track(
        "2100001",
        "Migration Walk",
        "Test Artist",
        "Test Album",
        trackNumber = 3,
        localUri = "opentune-offline://${AudioSources.safeId("2100001")}",
        quality = "FLAC"
    )
    private lateinit var frames: ByteArray

    @Before fun buildOldDownload() {
        cleanUp()
        val segments = FlacSegments()
        frames = segments.frames
        directory.mkdirs()
        File(directory, "init.mp4").writeBytes(segments.initialization)
        File(directory, "seg1.m4s").writeBytes(segments.first)
        File(directory, "seg2.m4s").writeBytes(segments.second)
        val manifest = segments.manifest("${Uri.fromFile(directory)}/")
        val stream = StreamInfo(
            dashManifest = manifest,
            mimeType = MimeTypes.APPLICATION_MPD,
            codec = "flac",
            quality = "LOSSLESS",
            bitDepth = 24,
            sampleRate = 96000
        )
        val item = MediaItem.Builder().setUri(
            app.sources.manifestUri(stream)
        ).setMimeType(MimeTypes.APPLICATION_MPD).build()
        DashDownloader.Factory(app.sources.downloadSource()).setExecutor {
            it.run()
        }.create(item).download(null)
        app.sources.saveOffline(track.id, stream)
        app.library.save(track)
        // The player reads file addresses without the cache. A real download has web addresses, so
        // the files go and only the cache stays.
        directory.listFiles()?.forEach { it.delete() }
    }

    @After fun cleanUp() {
        app.library.get(track.id)?.localUri?.takeIf {
            !it.startsWith("opentune-offline:")
        }?.let { val _ = runCatching { app.downloadFiles.delete(Uri.parse(it)) } }
        val _ = runCatching {
            if (app.sources.offlineFile(track.id).exists()) app.sources.removeOffline(track.id)
        }
        app.library.removeLocal(track.id)
        directory.deleteRecursively()
    }

    @Test fun anOldDownloadBecomesOneTaggedFlacFileAndTheSegmentsGo() = runBlocking {
        val migration = DownloadMigration(app)
        assertEquals(listOf(track.id), migration.pending().map { it.id })
        migration.move(track)
        val moved = app.library.get(track.id)!!
        assertFalse(
            "The track points to the file",
            moved.localUri!!.startsWith("opentune-offline:")
        )
        assertTrue(app.downloadFiles.readable(Uri.parse(moved.localUri)))
        assertTrue(
            app.library.isDownloadFile(DownloadFiles.keyOf("Test Artist - Migration Walk.flac"))
        )
        assertTrue("The segments are removed", !app.sources.offlineFile(track.id).exists())
        assertTrue(migration.pending().isEmpty())
        val file = app.contentResolver.openInputStream(Uri.parse(moved.localUri))!!.use {
            it.readBytes()
        }
        assertEquals("fLaC", file.copyOfRange(0, 4).toString(Charsets.US_ASCII))
        val head = file.copyOfRange(0, file.size - frames.size).toString(Charsets.ISO_8859_1)
        assertTrue("The title is tagged", head.contains("TITLE=Migration Walk"))
        assertTrue("The artist is tagged", head.contains("ARTIST=Test Artist"))
        assertTrue("The track number is tagged", head.contains("TRACKNUMBER=3"))
        assertArrayEquals(
            "The audio frames are the frames of the original",
            frames,
            file.copyOfRange(file.size - frames.size, file.size)
        )
    }

    @Test fun aDownloadThatCouldNotMoveLeavesTheDeviceWhenItIsRemoved() {
        // The storage takes no file, so the move at the start of the app fails as well.
        app.downloadFiles.writeFailure = {
            IOException("write failed: ENOSPC (No space left on device)")
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                lateinit var model: MainViewModel
                screen.onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    model.removeLocal(track)
                }
                val end = System.nanoTime() + 30_000_000_000L
                while (app.library.get(track.id)?.onDevice == true ||
                    app.sources.offlineFile(track.id).exists()
                ) {
                    check(System.nanoTime() < end) {
                        "The download is still there: ${model.state.value.message}"
                    }
                    Thread.sleep(20)
                }
            }
            assertEquals(
                emptyList<String>(),
                app.sources.cache.keys.filter { directory.name in it }
            )
        } finally {
            app.downloadFiles.writeFailure = null
            // A move that failed before the removal waits for its next try.
            WorkManager.getInstance(app).cancelUniqueWork("migrate-downloads").result.get()
        }
    }

    @Test fun aDownloadThatCannotMoveStaysAsItWas() = runBlocking {
        app.sources.cache.keys.filter {
            it.contains("seg2")
        }.forEach(app.sources.cache::removeResource)
        val migration = DownloadMigration(app)
        try {
            migration.move(track)
            fail("The move of a damaged download succeeded")
        } catch (_: Exception) { }
        assertEquals(
            "The track still points to its segments",
            track.localUri,
            app.library.get(track.id)!!.localUri
        )
        assertTrue("The segments stay", app.sources.offlineFile(track.id).exists())
        assertFalse(
            app.library.isDownloadFile(DownloadFiles.keyOf("Test Artist - Migration Walk.flac"))
        )
        assertEquals(listOf(track.id), migration.pending().map { it.id })
        assertEquals("No file is left in the folder", 0, migration.moveAll())
    }
}
