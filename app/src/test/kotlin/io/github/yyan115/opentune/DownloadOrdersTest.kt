package io.github.yyan115.opentune

import android.database.sqlite.SQLiteException
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.CutFileRecord
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.PartialDownload
import io.github.yyan115.opentune.playback.AudioSources
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The downloads in random orders of what a listener and a phone do, held against a plain model
 * of what the listener asked for. Songs, an album and a playlist are asked for, taken away,
 * stopped and tried again, while the connection goes and comes, Wi-Fi gives way to mobile data,
 * the storage fills, the memory card goes, the app ends, the listener signs out and a switch is
 * turned, also in the middle of a transfer. After each order the phone is well again and Android
 * runs the jobs. Then every file has its song and every song its file, nothing went over mobile
 * data against the setting, nothing that was taken away is back, and what was asked for is there.
 *
 * A fault names its seed and what happened. DOWNLOAD_SEED runs the seeds that it lists, and
 * DOWNLOAD_ORDERS runs more of them. The checks of a pull request run a few and the night runs
 * 2,000 that no earlier night had.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadOrdersTest {
    private val first = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private lateinit var stage: DownloadStage
    private lateinit var model: MainViewModel
    private lateinit var fresh: File

    private val app get() = stage.app
    private val storage get() = stage.storage
    private val jobs get() = WorkManager.getInstance(app)

    @Before fun install() {
        // The screen of the app has no player here.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(first).declareActionUnbindable(it) }
        // The app looks for waiting downloads on a thread of its own, which needs a WorkManager.
        WorkManagerTestInitHelper.initializeTestWorkManager(first)
        // Songs of eight segments give a transfer many places.
        val parts = List(8) { Random(it).nextBytes(1_000) }
        stage = DownloadStage(segments = true, picked = true, renames = true, parts)
        stage.picture = byteArrayOf(-1, -40, -1, -32)
        fresh = stage.photograph("fresh")
    }

    @After fun close() = stage.close()

    @Test fun everyOrderLeavesWhatTheListenerAskedForAndNothingElse() {
        val seeds = System.getenv("DOWNLOAD_SEED")?.split(',')?.map(String::toLong)
            ?: (0L until (System.getenv("DOWNLOAD_ORDERS")?.toLongOrNull() ?: ORDERS)).toList()
        val faults = seeds.asSequence().mapNotNull { Order(it).fault() }.take(FAULTS)
        assertEquals("The first faults", "", faults.joinToString("\n\n"))
    }

    private fun track(id: String) = Track(id, "Song $id", "Artist", "Album", artwork = COVER)

    /** The job of the downloads that waits for Android to run it. */
    private fun waitingJob(): WorkInfo? = jobs.getWorkInfosForUniqueWork(Downloads.WORK).get()
        .firstOrNull { it.state == WorkInfo.State.ENQUEUED }

    private fun openApp() {
        DownloadRetry.forgetAll()
        app.downloads.start()
        // The downloads follow the switches from the moment that they read them.
        val settings =
            ReflectionHelpers.getField<MutableStateFlow<*>>(app.settings, "mutable")
        until("the downloads follow the switches") { settings.subscriptionCount.value > 0 }
        model = MainViewModel(app)
        until("the screen read the library") { model.state.value.library.read }
    }

    /** Ends the screen and the downloads of the app of now, whose files the next one opens. */
    private fun endApp() {
        if (!::model.isInitialized) return
        val ending = listOf(
            model.viewModelScope,
            ReflectionHelpers.getField<CoroutineScope>(app.downloads, "scope")
        ).map { checkNotNull(it.coroutineContext[Job]) }
        ending.forEach { it.cancel() }
        // A dead app writes nothing, so what it still does here ends before the next one starts.
        until("the earlier app ends") { ending.all { it.isCompleted } }
        // One cache at a time may use a folder, and the next app opens the same one.
        val streamed =
            ReflectionHelpers.getField<Lazy<SimpleCache>>(app.sources, "streamingCache\$delegate")
        if (streamed.isInitialized()) streamed.value.release()
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < end) { "Waited for: $what" }
            if (Looper.myLooper() == Looper.getMainLooper()) shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private inner class Order(private val seed: Long) {
        private val random = Random(seed)
        private val steps = mutableListOf<String>()

        /** What was asked for and not taken away, and what was taken away and not asked again. */
        private val wanted = linkedSetOf<String>()
        private val taken = linkedSetOf<String>()

        /** Files of songs that were removed while the card was away, which nobody can delete. */
        private val left = mutableSetOf<String>()
        private val broken = mutableListOf<String>()

        private var full = false
        private var picked = true
        private var worker: DownloadWorker? = null

        /** Set on the threads of the run of the downloads, and on no other one. */
        private val ofTheRun = ThreadLocal<Boolean>()

        /** Whether something happens at a place now. The threads of that step pass no places. */
        @Volatile private var acting = false
        private var run: Job? = null

        /** What happens at the next places of the run of now, the first one first. */
        private val during = ArrayDeque<Pair<Int, () -> Unit>>()
        private var place = 0
        private var ended: File? = null

        private val saved get() = app.library.localTracks().filter { !it.isFile }.map { it.id }
        private val waiting
            get() = app.downloads.list.rows(0, 100).filterNot { it.failed }.map { it.track.id }
        private val failed
            get() = app.downloads.list.rows(0, 100).filter { it.failed }.map { it.track.id }
        private val signedIn get() = app.tidal.signedIn
        private val settings get() = app.settings.state.value
        private val away get() = storage.away

        fun fault(): String? {
            try {
                begin()
                repeat(STEPS) {
                    step()
                    if (broken.isNotEmpty()) return report()
                }
                settle()
                check()
            } catch (error: Throwable) {
                broken += "${error.javaClass.simpleName}: ${error.message}"
                broken += error.stackTrace.take(8).joinToString("\n") { "  at $it" }
            }
            return if (broken.isEmpty()) null else report()
        }

        private fun report() = "seed $seed\n" + broken.joinToString("\n") + "\nafter:\n" +
            steps.joinToString("\n") + "\nlog:\n" + stage.log().joinToString("\n")

        private fun begin() {
            jobs.cancelAllWork().result.get()
            jobs.pruneWork().result.get()
            storage.away = false
            storage.full = false
            stage.network = PhoneNetwork.WIFI
            endApp()
            stage.startFrom(fresh)
            picked = random.nextBoolean()
            ReflectionHelpers.setField(stage, "segments", random.nextBoolean())
            app.settings.update {
                it.copy(
                    downloadOnWifi = random.nextBoolean(),
                    offline = false,
                    downloadFolder = if (picked) storage.tree.toString() else ""
                )
            }
            steps += "Wi-Fi only ${settings.downloadOnWifi}, ${if (picked) "a card" else "music"}"
            watch()
            openApp()
            if (random.nextBoolean()) network(PhoneNetwork.MOBILE)
        }

        /** Each request and each call to the storage is a place where something can happen. */
        private fun watch() {
            storage.step = { reach() }
            stage.trouble = { request ->
                if (ofTheRun.get() == true && request.url.host in SONG_HOSTS &&
                    stage.network == PhoneNetwork.MOBILE && settings.downloadOnWifi
                ) {
                    broken += "over mobile data with Wi-Fi only: ${request.url}"
                }
                reach()
                null
            }
        }

        private fun reach() {
            // The transfer of segments runs on threads of its own. While one thing happens, the
            // threads that it starts, such as the one of a removal, start no other one beside it.
            if (worker == null || ofTheRun.get() != true || acting) return
            synchronized(during) { passAPlace() }
        }

        private fun passAPlace() {
            if (acting) return
            place++
            val next = during.firstOrNull() ?: return
            val turns = ReflectionHelpers.getField<Any>(app.downloads, "turns")
            // What the listener does waits for the step of the library that runs here.
            if (place < next.first || Thread.holdsLock(app.library) || Thread.holdsLock(turns) ||
                app.library.writableDatabase.inTransaction()
            ) {
                return
            }
            during.removeFirst()
            acting = true
            // A sign-out interrupts the thread of the download. The step goes on without the
            // mark, and the download gets it afterwards.
            val interrupted = Thread.interrupted()
            try {
                next.second()
            } catch (error: Throwable) {
                // The download would take an error of a step for one of its own.
                broken += "a step failed in a transfer: ${error.stackTraceToString().take(1500)}"
            } finally {
                acting = false
                if (interrupted || Thread.interrupted()) Thread.currentThread().interrupt()
            }
        }

        private fun step() {
            if (random.nextInt(5) < 2) {
                // Android runs the job, and things happen while it does.
                var at = 0
                repeat(random.nextInt(5)) {
                    at += 1 + random.nextInt(10)
                    during += at to event()
                }
                val _ = androidRuns()
                during.clear()
            } else {
                event()()
            }
        }

        private var last: (() -> Unit)? = null

        /**
         * The kinds of things that happen, each with how often it does in every order. An order
         * takes some of them far more often and leaves others out, so that a few meet in it often.
         */
        private val kinds: List<Pair<Int, (Int) -> Unit>> by lazy {
            listOf<Pair<Int, (Int) -> Unit>>(
                3 to { which -> ask(listOf(IDS[which])) },
                1 to { _ -> ask(ALBUM) },
                1 to { _ -> ask(PLAYLIST) },
                3 to { which -> takeAway(which) },
                1 to { _ -> stopAll() },
                1 to { _ -> if (worker != null) stopByAndroid() else openTheApp() },
                1 to { which -> tryAgain(which) },
                1 to { _ -> network(PhoneNetwork.NONE) },
                2 to { _ -> network(PhoneNetwork.WIFI) },
                1 to { _ -> network(PhoneNetwork.MOBILE) },
                1 to { _ -> fill() },
                1 to { _ -> makeRoom() },
                1 to { _ -> card(away = true) },
                1 to { _ -> card(away = false) },
                1 to { _ -> if (worker != null) endsInTheMiddle() else restart() },
                1 to { _ -> if (signedIn) signOut() else signIn() },
                1 to { _ -> wifiSwitch() },
                1 to { _ -> offlineSwitch() },
                1 to { _ -> signIn() }
            ).mapIndexed { number, (usual, event) ->
                // The requests for songs are in every order.
                val times = OFTEN[random.nextInt(OFTEN.size)]
                (if (number == 0) usual * maxOf(1, times) else usual * times) to event
            }
        }

        private fun event(): () -> Unit {
            val again = last
            if (again != null && random.nextInt(10) == 0) {
                return {
                    steps += "the same once more"
                    again()
                }
            }
            val which = random.nextInt(IDS.size)
            var rest = random.nextInt(kinds.sumOf { it.first })
            val kind = kinds.first { (times, _) ->
                rest -= times
                rest < 0
            }.second
            val event = { kind(which) }
            last = event
            return event
        }

        /** Runs [action] of the screen on the main thread and waits for the work that it starts. */
        private fun screen(action: MainViewModel.() -> Any?) {
            val started = AtomicReference<List<Job>>()
            val start = Runnable {
                val root = checkNotNull(model.viewModelScope.coroutineContext[Job])
                val before = root.children.toSet()
                val given = model.action()
                started.set(
                    (given as? Job)?.let(::listOf) ?: (root.children.toSet() - before).toList()
                )
            }
            val onMain = Looper.myLooper() == Looper.getMainLooper()
            if (onMain) start.run() else check(Handler(Looper.getMainLooper()).post(start))
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (started.get()?.all { it.isCompleted } != true) {
                check(System.nanoTime() < end) {
                    "The screen waited too long, after ${steps.last()}"
                }
                if (onMain) shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(1)
            }
        }

        private fun ask(ids: List<String>) {
            steps += "asked for ${ids.joinToString { it.takeLast(1) }}"
            val refused = !signedIn || settings.offline
            screen {
                if (ids.size == 1) download(track(ids.single())) else downloadAll(ids.map(::track))
            }
            val there = waiting.toSet() + saved
            ids.forEach { id ->
                if (id in there) {
                    wanted += id
                    taken -= id
                } else if (!refused && !full) {
                    broken += "asked for ${id.takeLast(1)} and it is neither queued nor here"
                }
            }
        }

        private fun takeAway(which: Int) {
            val held = (saved + waiting + failed).distinct()
            if (held.isEmpty()) return
            val id = held[which % held.size]
            val song = app.library.get(id)?.takeIf { it.onDevice }
            if (song != null) {
                steps += "removed ${id.takeLast(1)}"
                if (away) song.localUri?.let(left::add)
                screen { removeLocal(song) }
            } else {
                steps += "cancelled ${id.takeLast(1)}"
                screen { cancelDownload(track(id)) }
            }
            val arrived = song == null && id in saved
            if (id !in waiting && id !in failed && id !in saved) {
                wanted -= id
                taken += id
            } else if (!full && !arrived) {
                broken += "took ${id.takeLast(1)} away and it is still there"
            }
        }

        private fun stopAll() {
            steps += "stopped all"
            val before = waiting
            screen { cancelAllDownloads() }
            val after = waiting.toSet() + saved
            before.filter { it !in after }.forEach {
                wanted -= it
                taken += it
            }
            if (!full && waiting.isNotEmpty()) broken += "stopped all and ${waiting.size} wait"
        }

        private fun openTheApp() {
            steps += "opened the app"
            app.downloads.tryAgain()
        }

        private fun tryAgain(which: Int) {
            val again = failed
            if (again.isEmpty()) openTheApp() else ask(listOf(again[which % again.size]))
        }

        private fun network(to: PhoneNetwork) {
            steps += "network $to"
            stage.network = to
        }

        private fun fill() {
            if (full) return
            steps += "storage full"
            full = true
            storage.full = true
            limitLibrary(toWhatItHolds = true)
        }

        private fun makeRoom() {
            if (!full) return
            steps += "storage has room"
            full = false
            storage.full = false
            limitLibrary(toWhatItHolds = false)
        }

        /** A storage without room gives the library no further page. */
        private fun limitLibrary(toWhatItHolds: Boolean) {
            val database = app.library.writableDatabase
            database.beginTransaction()
            try {
                val pages = database.rawQuery("PRAGMA page_count", null).use {
                    it.moveToFirst()
                    it.getLong(0)
                }
                val most = if (toWhatItHolds) pages * database.pageSize else 1L shl 40
                val _ = database.setMaximumSize(most)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }

        private fun card(away: Boolean) {
            if (!picked || storage.away == away) return
            steps += if (away) "card gone" else "card back"
            storage.away = away
        }

        private fun stopByAndroid() {
            steps += "stopped by Android"
            val running = worker ?: return
            ReflectionHelpers.callInstanceMethod<Unit>(
                running,
                "stop",
                ClassParameter.from(Int::class.javaPrimitiveType!!, 1)
            )
            run?.cancel()
        }

        private fun endsInTheMiddle() {
            steps += "the app ends here"
            ended = photograph()
            during.clear()
            stopByAndroid()
        }

        private fun restart() {
            steps += "the app ends and starts"
            startAgain(photograph())
        }

        /** What the device holds now. A file that a thread renames in that moment is read again. */
        private fun photograph(): File = try {
            stage.photograph("ended")
        } catch (error: IOException) {
            stage.photograph("ended")
        }

        private fun startAgain(device: File) {
            endApp()
            stage.startFrom(device)
            watch()
            if (full) limitLibrary(toWhatItHolds = true)
            openApp()
        }

        private fun signOut() {
            steps += "signed out"
            val lost = (waiting + failed).filter { it !in saved }
            if (worker != null) stage.signOut() else screen { signOut() }
            val interrupted = Thread.interrupted()
            until("the sign-out") { !signedIn }
            if (interrupted) Thread.currentThread().interrupt()
            lost.forEach {
                wanted -= it
                taken += it
            }
        }

        private fun signIn() {
            if (signedIn) return
            steps += "signed in"
            // What a sign-in does before it keeps the session: a sign-out that could not be
            // written to its end is finished.
            val entered = CoroutineScope(Dispatchers.IO).launch { app.account.enter("9") }
            until("the sign-in") { entered.isCompleted }
            val trouble = stage.trouble
            ReflectionHelpers.callInstanceMethod<Unit>(stage, "connect")
            stage.trouble = trouble
            app.downloads.goOn()
        }

        private fun switched(change: MainViewModel.() -> Unit) {
            screen { change() }
            // The downloads hear of the switch on a thread of their own.
            val rule = if (settings.downloadOnWifi) NetworkType.UNMETERED else NetworkType.CONNECTED
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!settings.offline && worker == null && waiting.isNotEmpty() &&
                waitingJob()?.constraints?.requiredNetworkType != rule && System.nanoTime() < end
            ) {
                Thread.sleep(1)
            }
        }

        private fun wifiSwitch() {
            if (worker != null && !settings.downloadOnWifi &&
                stage.network == PhoneNetwork.MOBILE
            ) {
            }
            steps += "Wi-Fi only ${!settings.downloadOnWifi}"
            switched { settings { it.copy(downloadOnWifi = !it.downloadOnWifi) } }
        }

        private fun offlineSwitch() {
            steps += "offline ${!settings.offline}"
            switched { settings { it.copy(offline = !it.offline) } }
        }

        /** Runs the waiting job as Android does, when the network and the storage fit its rule. */
        private fun androidRuns(): Boolean {
            val job = waitingJob() ?: return false
            val wifiOnly = job.constraints.requiredNetworkType == NetworkType.UNMETERED
            val fits = stage.network == PhoneNetwork.WIFI ||
                (!wifiOnly && stage.network == PhoneNetwork.MOBILE)
            if (!fits || (job.constraints.requiresStorageNotLow() && full)) return false
            steps += "Android runs the job"
            val running = TestListenableWorkerBuilder<DownloadWorker>(app)
                .setId(job.id)
                .setInputData(
                    workDataOf(
                        Downloads.WIFI_ONLY to wifiOnly,
                        Downloads.FOR_ROOM to job.constraints.requiresStorageNotLow()
                    )
                )
                .build()
            var result: ListenableWorker.Result? = null
            var thrown: Throwable? = null
            place = 0
            val ofRun = CoroutineScope(Dispatchers.IO + ofTheRun.asContextElement(true))
            val next = ofRun.launch(start = CoroutineStart.LAZY) {
                try {
                    result = running.doWork()
                } catch (error: Throwable) {
                    // A job that Android stopped ends with the error of its last call.
                    if (!running.isStopped && error !is SQLiteException) thrown = error
                }
            }
            worker = running
            run = next
            next.start()
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!next.isCompleted) {
                if (System.nanoTime() > end) {
                    outOfTime(20, "a run that does not end, after\n${steps.joinToString("\n")}")
                }
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(1)
            }
            worker = null
            thrown?.let { throw it }
            shadowOf(Looper.getMainLooper()).idle()
            if (result == ListenableWorker.Result.success()) {
                jobs.cancelWorkById(job.id).result.get()
            }
            ended?.let {
                ended = null
                startAgain(it)
            }
            return true
        }

        /** The phone is well again, and Android runs the jobs until there is none. */
        private fun settle() {
            steps += "-- the phone is well again"
            card(away = false)
            makeRoom()
            network(PhoneNetwork.WIFI)
            signIn()
            if (settings.offline) offlineSwitch()
            if (settings.downloadOnWifi) wifiSwitch()
            var runs = 0
            while (runs < RUNS && androidRuns()) runs++
            if (waiting.isNotEmpty()) {
                broken += "${waiting.size} songs wait and " +
                    (if (waitingJob() == null) "no job does" else "$runs runs did not take them")
            }
            app.downloads.cleanUp()
        }

        private fun check() {
            val here = saved.toSet()
            val missing = wanted - here
            if (missing.isNotEmpty()) {
                broken += "asked for and not here: ${missing.map { it.takeLast(1) }}, failed: " +
                    "${failed.map { it.takeLast(1) }}"
            }
            val back = taken.filter { it in here || it in waiting }
            if (back.isNotEmpty()) broken += "taken away and back: ${back.map { it.takeLast(1) }}"
            val unasked = here - wanted
            if (unasked.isNotEmpty()) {
                broken += "here and not asked for: ${unasked.map { it.takeLast(1) }}"
            }
            files(here)
        }

        private fun files(here: Set<String>) {
            val files = storage.files()
            val songs = app.library.localTracks().filter {
                !it.isFile
            }.map { it.localUri.orEmpty() }
            val whole = ReflectionHelpers.getField<ByteArray>(stage, "whole")
            val direct = !ReflectionHelpers.getField<Boolean>(stage, "segments")
            files.filter { it.uri !in songs && it.uri !in left }.forEach {
                broken += "a file without a song: ${it.name}, hidden ${it.hidden}"
            }
            songs.filter { uri -> files.none { it.uri == uri } }.forEach {
                broken += "a song without its file: $it"
            }
            files.filter {
                it.uri in songs &&
                    (it.hidden || (direct && !it.bytes.contentEquals(whole)))
            }
                .forEach { broken += "the file ${it.name} of a song is not whole" }
            if (files.count { it.uri in songs } != here.size) {
                broken +=
                    "${here.size} songs and ${files.count { it.uri in songs }} files of theirs"
            }
            here.filter { it in waiting || it in failed }.forEach {
                broken += "${it.takeLast(1)} is here and still in the queue"
            }
            if (app.downloads.unsaved.entries().isNotEmpty()) broken += "a file is noted as unsaved"
            if (CutFileRecord(
                    File(app.filesDir, "cut-download-files.txt")
                ).entries().isNotEmpty()
            ) {
                broken += "a file is on record as cut"
            }
            if (waiting.isEmpty()) {
                if (PartialDownload.kept(app).isNotEmpty()) broken += "a percentage is kept"
                File(app.filesDir, "downloads").list().orEmpty().forEach {
                    broken +=
                        "a part is kept: $it of ${IDS.find { id ->
                            it.startsWith(AudioSources.safeId(id))
                        }}"
                }
                if (app.sources.cache.keys.isNotEmpty()) broken += "segments are kept"
            }
        }
    }

    private companion object {
        /** The servers of the audio and of the covers of songs. */
        val SONG_HOSTS = setOf("audio.example.test", "resources.tidal.com")
        const val COVER = "https://resources.tidal.com/images/a/b/c/320x320.jpg"
        val IDS = (1..5).map { "260010$it" }
        val ALBUM = IDS.subList(0, 3)
        val PLAYLIST = IDS.subList(2, 4)
        const val ORDERS = 6L
        val OFTEN = listOf(0, 1, 1, 6)
        const val STEPS = 16
        const val RUNS = 40
        const val FAULTS = 4
    }
}
