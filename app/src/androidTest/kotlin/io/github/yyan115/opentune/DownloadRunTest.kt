package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DownloadCancelReceiver
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.EarlierDownloads
import io.github.yyan115.opentune.data.PartialDownload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One job of Android works through the queue, one song at a time and in order, and it follows the
 * listener: a cancelled song makes room for the next one, offline mode and the switch for mobile
 * data count from the next song on, and a song that is added at any moment is downloaded. The jobs
 * run in the real WorkManager, and the service is a fake one on the device.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadRunTest {
    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val manager get() = WorkManager.getInstance(app)
    private val list get() = app.downloads.list
    private val songs = (1..8).map { Track("220040$it", "Run $it", "Queue Artist") }

    @Before fun serveTheStream() {
        app.settings.update { it.copy(offline = false, downloadOnWifi = false) }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio += mapOf(
            "init.mp4" to segments.initialization,
            "seg1.m4s" to segments.first,
            "seg2.m4s" to segments.second
        )
    }

    @After fun removeTheFiles() {
        tidal.slow = null
        tidal.hold = null
        // Waits until no song has its turn, so every file that is saved is found.
        queue.clear()
        songs.forEach { song ->
            app.library.get(song.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
        }
        app.settings.update { it.copy(offline = false) }
    }

    private fun until(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError("After $seconds s: $what. ${state()}")
            }
            Thread.sleep(20)
        }
    }
    private fun state() =
        "${list.waiting()} wait, ${list.failed()} failed, ${app.downloads.transfer.value} runs, " +
            "jobs ${manager.getWorkInfosForUniqueWork(Downloads.WORK).get().map { it.state }}"
    private fun saved(song: Track) = app.library.get(song.id)?.onDevice == true

    /** The songs whose stream the app asked for, in order. */
    private fun asked() = tidal.log.toList().filter {
        it.contains("playbackinfopostpaywall")
    }.map { it.substringAfter("tracks/").substringBefore('/') }

    @Test fun everySongIsSavedOnceAndInOrder() {
        app.downloads.add(songs)
        until("every song is saved") { songs.all(::saved) && list.waiting() == 0 }
        assertEquals(songs.map(Track::id), asked())
        assertEquals("No download failed", 0, list.failed())
    }

    @Test fun onlyOneJobIsQueuedHoweverManySongsWait() {
        tidal.slow = "playbackinfopostpaywall" to 500
        songs.forEach { app.downloads.add(listOf(it)) }
        assertTrue(
            "${state()}",
            manager.getWorkInfosForUniqueWork(Downloads.WORK).get().count {
                !it.state.isFinished
            } <= 1
        )
        assertEquals(
            "No song has a job of its own",
            0,
            manager.getWorkInfosByTag(EarlierDownloads.TAG).get().count {
                !it.state.isFinished
            }
        )
    }

    @Test fun aSongThatIsAddedAtAnyMomentIsDownloaded() {
        // The songs come one by one, some while the job runs and some in the moment in which it
        // ends.
        songs.forEachIndexed { index, song ->
            app.downloads.add(listOf(song))
            Thread.sleep(index * 60L)
        }
        until("every song is saved and has left the queue") {
            songs.all(::saved) && list.waiting() == 0
        }
    }

    @Test fun aCancelledSongLeavesNothingAndTheNextOneStarts() {
        // The server holds the second segment until the cancel was handled. Android delivers the
        // broadcast of the cancel when it can, and a song that finishes before that leaves the
        // queue as well, so only a song that cannot finish shows that the cancel took it out.
        tidal.hold = "seg2"
        app.downloads.add(songs.take(2))
        until("the first song runs") { PartialDownload.progress(app, songs[0].id) > 0 }
        DownloadCancelReceiver.intent(app, songs[0]).send()
        until("the first song left the queue") { !list.waits(songs[0].id) }
        tidal.hold = null
        until("the first song is gone") { app.downloads.transfer.value?.trackId != songs[0].id }
        until("the second song is saved") { saved(songs[1]) }
        assertFalse(saved(songs[0]))
        assertEquals(
            "Nothing of the cancelled song is kept",
            0,
            PartialDownload.progress(app, songs[0].id)
        )
        assertFalse(app.sources.offlineFile(songs[0].id).exists())
    }

    // Fixes: Cancel in the download notification answering late on Android 13 and earlier
    @Test fun aCancelFromTheNotificationIsHandledWhileAnotherAppIsSlowWithABroadcast() {
        // Android 13 and earlier hand the background broadcasts of all apps to their receivers one
        // after another. A receiver of the tests holds that queue for 12 s, as an app of the system
        // image did for 25 s, and the listener presses Cancel in the notification.
        val slow = 12_000L
        tidal.hold = "seg2"
        app.downloads.add(songs.take(1))
        until("the song runs") { PartialDownload.progress(app, songs[0].id) > 0 }
        val receiver = SlowBroadcast(app, slow)
        receiver.send()
        try {
            val stood = PhoneClock.phone.stoodStill()
            val from = System.currentTimeMillis()
            DownloadCancelReceiver.intent(app, songs[0]).send()
            until("the song left the queue behind the slow broadcast") { !list.waits(songs[0].id) }
            // A cancel that waits for the broadcast comes after the receiver has returned.
            assertFalse("The cancel waited for the slow broadcast", receiver.returned)
            // The time in which the phone stood still is none of the cancel's.
            val took = System.currentTimeMillis() - from - (PhoneClock.phone.stoodStill() - stood)
            assertTrue("The cancel took $took ms", took <= 6_000)
        } finally {
            tidal.hold = null
            // The slow receiver has returned before the next test, which may wait for a broadcast.
            receiver.awaitReturn()
        }
    }

    // Fixes: Song saved after its download was cancelled at the last moment
    @Test fun aSongThatLeftTheQueueByACancelIsNotSavedWhateverTheMomentOfTheCancel() {
        // The server holds the second segment, so the song cannot finish while this test takes the
        // lock of the library. The test lets the transfer end then, and the save of the finished
        // song waits for that lock. The cancel comes at the step after the file is complete, on a
        // slow device as on a fast one. A transfer that is not held ends within milliseconds, too
        // soon for a test to take the lock before the save.
        tidal.hold = "seg2"
        app.downloads.add(songs.take(1))
        until("the song runs") { PartialDownload.progress(app, songs[0].id) > 0 }
        val left = synchronized(app.library) {
            tidal.hold = null
            until("the finished song waits to be saved") {
                Thread.getAllStackTraces().values.any { trace ->
                    trace.any { it.className.endsWith("DownloadWorker") } &&
                        trace.any {
                            it.className.endsWith("LibraryStore") &&
                                it.methodName == "atomically"
                        }
                }
            }
            app.downloads.cancel(songs[0].id)
            !list.waits(songs[0].id)
        }
        until("the run is over") { app.downloads.transfer.value == null }
        if (left) {
            assertFalse(
                "The song left the queue by the cancel, so it is not saved",
                saved(songs[0])
            )
            assertEquals(
                "Nothing of the cancelled song is kept",
                0,
                PartialDownload.progress(app, songs[0].id)
            )
            assertFalse(app.sources.offlineFile(songs[0].id).exists())
        } else {
            assertTrue("The cancel was refused, so the song is saved", saved(songs[0]))
        }
    }

    @Test fun cancelAllStopsTheSongThatRunsAndTheOnesThatWait() {
        tidal.slow = "seg2" to 1_500
        app.downloads.add(songs)
        until("the first song runs") { PartialDownload.progress(app, songs[0].id) > 0 }
        app.downloads.cancelAll()
        assertEquals(0, list.waiting())
        until("nothing runs") { app.downloads.transfer.value == null }
        tidal.slow = null
        assertTrue("No song is saved after that", songs.none(::saved))
        assertEquals(
            emptySet<String>(),
            PartialDownload.kept(app) intersect songs.map(Track::id).toSet()
        )
    }

    @Test fun offlineModeHoldsTheQueueAndTheQueueGoesOnAfterIt() {
        tidal.slow = "seg2" to 700
        app.downloads.add(songs.take(3))
        until("the first song runs") { PartialDownload.progress(app, songs[0].id) > 0 }
        app.settings.update { it.copy(offline = true) }
        until("nothing runs") { app.downloads.transfer.value == null }
        Thread.sleep(500)
        assertEquals("Every song still waits or is saved", 3, list.waiting() + songs.count(::saved))
        assertNull(app.downloads.transfer.value)
        tidal.slow = null
        app.settings.update { it.copy(offline = false) }
        until("every song is saved") { songs.take(3).all(::saved) }
        assertEquals(0, list.failed())
    }

    @Test fun theSwitchForMobileDataLeavesTheSongThatRunsAloneAndCountsForTheNext() {
        tidal.hold = "seg2"
        app.downloads.add(songs.take(2))
        until("the first song runs") { PartialDownload.progress(app, songs[0].id) > 0 }
        assertEquals(NetworkType.CONNECTED, rules().single())
        app.settings.update { it.copy(downloadOnWifi = true) }
        // The first song goes on now, and the second one waits at its first request, so the job of
        // the new rule stays until the test has seen it.
        tidal.hold = "${songs[1].id}/playbackinfo"
        until("the rule of the job is Wi-Fi") { rules() == listOf(NetworkType.UNMETERED) }
        assertTrue("The song that ran was finished first", saved(songs[0]))
        assertEquals("The first song was asked for once", 1, asked().count { it == songs[0].id })
        app.settings.update { it.copy(downloadOnWifi = false) }
        tidal.hold = null
        until("the second song is saved") { saved(songs[1]) }
    }
    private fun rules() = manager.getWorkInfosForUniqueWork(Downloads.WORK).get().filter {
        !it.state.isFinished
    }.map { it.constraints.requiredNetworkType }

    @Test fun theDownloadsThatWaitInAnEarlierVersionMoveIntoTheQueueInTheirOrder() {
        app.settings.update { it.copy(offline = true) }
        // The jobs of version 0.8.4: one for each song, with the song in its data and its place as
        // a tag. They wait for an idle device, which a device in a test is not.
        val waiting = Constraints.Builder().setRequiresDeviceIdle(true).build()
        fun job(song: Track, order: Long, constraints: Constraints) =
            OneTimeWorkRequestBuilder<DownloadWorker>().setInputData(
                workDataOf("track" to JsonCodec.encodeTrack(song).toString())
            )
                .setConstraints(constraints).addTag("audio-download").addTag(
                    "track:${song.id}"
                ).addTag("order:" + order.toString().padStart(19, '0')).build()
        songs.forEach(app.library::save)
        // They were queued out of order, as a download that was queued again for another network.
        songs.withIndex().toList().shuffled(java.util.Random(3)).forEach { (index, song) ->
            manager.enqueueUniqueWork(
                "download:${song.id}",
                androidx.work.ExistingWorkPolicy.KEEP,
                job(song, 100L + index, waiting)
            ).result.get()
        }
        val from = System.currentTimeMillis()
        EarlierDownloads(app).moveTo(list)
        assertEquals(songs.map(Track::id), list.rows(0, 20).map { it.track.id })
        assertEquals(
            "No job of the earlier version is left",
            0,
            manager.getWorkInfosByTag("audio-download").get().count {
                !it.state.isFinished
            }
        )
        assertTrue(
            app.debugLog.entries().any {
                it.at >= from &&
                    it.text == "8 downloads taken over from the queue of an earlier version"
            }
        )
        EarlierDownloads(app).moveTo(list)
        assertEquals("A second start changes nothing", 8, list.waiting())
        app.settings.update { it.copy(offline = false) }
        until("every song is saved") { songs.all(::saved) }
    }

    @Test fun aJobOfAnEarlierVersionThatAndroidStartsMovesItsSong() {
        app.settings.update { it.copy(offline = true) }
        manager.enqueue(
            OneTimeWorkRequestBuilder<DownloadWorker>().setInputData(
                workDataOf("track" to JsonCodec.encodeTrack(songs[0]).toString())
            ).addTag("audio-download").build()
        ).result.get()
        until("the song is in the queue") { list.waits(songs[0].id) }
        assertNotNull(list.next())
    }

    @Test fun aSongIsLoggedAsQueuedOnlyWhenItWasAdded() {
        app.settings.update { it.copy(offline = true) }
        val from = System.currentTimeMillis()
        repeat(3) { app.downloads.add(songs) }
        app.downloads.add(songs.take(1))
        val lines = app.debugLog.entries().filter {
            it.at >= from && it.category == DebugLog.Category.DL && it.text.contains("queued")
        }.map { it.text }
        assertEquals(listOf("8 downloads queued: any network"), lines)
    }
}
