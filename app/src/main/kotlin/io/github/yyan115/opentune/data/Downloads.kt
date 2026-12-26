package io.github.yyan115.opentune.data

import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Track
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The downloads of the app. The queue is one stored [list], and one job of Android works through
 * it, one song at a time. Android decides when that job may run, by its rule for the network, and
 * starts it again after it had to stop. The player service and the screens share this class.
 */
@UnstableApi
class Downloads(private val app: OpenTuneApp) {
    val list = DownloadList(app.library)

    /** The files that are written and not saved yet, see [UnsavedFiles]. */
    val unsaved = UnsavedFiles(app)

    private val current = MutableStateFlow<DownloadTransfer?>(null)

    /** The song that is downloaded now. */
    val transfer = current.asStateFlow()

    /**
     * The turn of one song. [cancelled] is true once the listener cancelled it, and the transfer
     * then stops.
     */
    inner class Turn(val track: Track) {
        @Volatile var cancelled = false
            private set
        private var committed = false

        /** Stops a transfer that waits for data. It is set while one runs. */
        @Volatile var interrupt: (() -> Unit)? = null

        /**
         * Cancels the turn. A song whose file is complete is saved at once and cannot be cancelled
         * any more, which this says with false.
         */
        @Synchronized
        internal fun cancel(): Boolean {
            if (committed) return false
            cancelled = true
            interrupt?.invoke()
            return true
        }

        /**
         * The step before the song is saved. It says false when the listener cancelled before, and
         * from then on a cancel is refused.
         */
        @Synchronized
        fun commit(): Boolean {
            if (cancelled) return false
            committed = true
            return true
        }

        fun progress(percent: Int) {
            current.value = DownloadTransfer(track.id, percent)
        }
    }

    /** One run of the job, under the rule for the network that the job was queued with. */
    class Run internal constructor(val wifiOnly: Boolean)

    // The lock covers who works through the list. A run ends under it when nothing is left, so a
    // song that is added at that moment either is seen by the run or starts a new one.
    private val lock = Any()
    private var run: Run? = null
    private var turn: Turn? = null
    private val nudge = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var earlierTaken = false

    /**
     * Takes over the queue of an earlier version, once. It runs before anything else is added, so
     * that those downloads keep their place at the front.
     */
    @Synchronized private fun takeEarlier() {
        if (earlierTaken) return
        earlierTaken = true
        try {
            EarlierDownloads(app).moveTo(list)
        } catch (error: Exception) {
            app.debugLog.fault(Fault.DOWNLOAD_MOVE_FAILED, "queue of an earlier version", error)
        }
    }

    /**
     * Called once when the app starts. Downloads that wait follow the switch for mobile data and
     * the offline mode from then on.
     */
    fun start() {
        scope.launch {
            takeEarlier()
            cleanUp()
            // The job is there already in most cases. It is missing after its record was lost, such
            // as when the data of the system was cleared.
            queueJob(ExistingWorkPolicy.KEEP)
            app.settings.state.map {
                it.offline to it.downloadOnWifi
            }.distinctUntilChanged().drop(1).collect {
                wake()
                nudge.trySend(Unit)
            }
        }
    }

    private val wifiOnly get() = app.settings.state.value.downloadOnWifi
    private val offline get() = app.settings.state.value.offline

    /**
     * Queues the download of [tracks]. They run one at a time in the order in which they were
     * queued, and a song that waits already is not queued again.
     */
    fun add(tracks: List<Track>) {
        takeEarlier()
        val count = try {
            list.add(tracks.map { Download(it) })
        } catch (error: SQLiteException) {
            // A long list goes in by parts. The parts before the error wait already, and they need
            // a job as well.
            turns.wake()
            throw error
        }
        if (count == 0) return
        val rule = if (wifiOnly) "Wi-Fi only" else "any network"
        if (count == 1 && tracks.size == 1) {
            app.debugLog.add(
                DebugLog.Category.DL,
                "download queued: $rule",
                DebugLog.song(tracks.single())
            )
        } else {
            app.debugLog.add(DebugLog.Category.DL, "$count downloads queued: $rule")
        }
        wake()
    }

    /** Takes over a download that an earlier version queued as a job of its own. */
    internal fun takeOver(track: Track) {
        if (list.add(listOf(Download(track))) > 0) wake()
    }

    /** Cancels the download of a song that waits or runs. Nothing of it stays behind. */
    fun cancel(trackId: String) {
        synchronized(lock) {
            val running = turn?.takeIf { it.track.id == trackId }
            // The song leaves the queue only when the cancel is accepted, so a song that left it is
            // never saved.
            if (running?.cancel() == false) return
            list.remove(trackId)
            // A transfer that runs ends by itself and then removes what it fetched.
            if (running != null) {
                nudge.trySend(Unit)
                return
            }
        }
        drop(trackId)
    }

    /**
     * Cancels every download that waits or runs. Downloads that finished stay on the device, and a
     * failed one stays in the list until it is cleared.
     */
    fun cancelAll() = dropKept(stopAll())

    /**
     * The quick part of [cancelAll]: nothing waits any more, and the transfer that runs is told to
     * stop, also when the list of the waiting downloads cannot be written. It gives the song that
     * ran, if one did, and [dropKept] removes what the tries of the other songs kept.
     */
    fun stopAll(): String? = synchronized(lock) {
        try {
            list.removeWaiting()
        } finally {
            turn?.also {
                it.cancel()
                nudge.trySend(Unit)
            }
        }
        turn?.track?.id
    }

    /** Removes what the tries of the songs that left the queue kept, except for [running]. */
    fun dropKept(running: String?) {
        PartialDownload.kept(app).filter {
            it != running && !list.waits(it) && !playsFromSegments(it)
        }.forEach(::drop)
    }

    /** A download of an earlier version is its segments until it moves, see [DownloadMigration]. */
    private fun playsFromSegments(trackId: String) =
        app.library.get(trackId)?.localUri?.startsWith("opentune-offline:") == true

    /**
     * Removes what a stop of the app left behind: the parts that the tries of songs kept when the
     * songs are not in the queue any more, and the files that an earlier run of the app began or
     * wrote and did not save. It runs when the app starts and when a run starts, and it leaves the
     * song that has its turn alone. The start of the app and the start of a run can come together,
     * so the second one waits for the first.
     */
    fun cleanUp() = synchronized(cleaning) { removeLeftovers() }

    private val cleaning = Any()

    private fun removeLeftovers() {
        try {
            dropKept(synchronized(lock) { turn?.track?.id })
            unsaved.removeUnsaved()
            app.downloadFiles.removeUnfinished()
        } catch (error: Exception) {
            app.debugLog.fault(Fault.FILE_DELETE_FAILED, "leftovers of downloads", error)
        }
    }

    /**
     * Saves a finished download in one step of the library: the song with its file, the record of
     * the file and the leave from the queue. An error or a stop leaves all of it undone, never a
     * song that is saved without the record of its file or that is still in the queue. The file is
     * not removed once this has returned.
     */
    internal fun saveFinished(saved: Track, file: DownloadFiles.Stored) {
        app.library.atomically {
            app.library.saveDownload(saved, file.key)
            list.remove(saved.id)
        }
        list.announce()
        unsaved.saved(UnsavedFiles.Entry(saved.id, file.uri.toString()))
    }

    private fun drop(trackId: String) {
        try {
            PartialDownload(app, trackId).drop()
        } catch (error: Exception) {
            app.debugLog.fault(
                Fault.FILE_DELETE_FAILED,
                "partial download of a cancelled download",
                error
            )
        }
    }

    /**
     * Makes sure that a job works through the list. A job that waits for its network is replaced,
     * so that it follows the rule of now.
     */
    private fun wake() = synchronized(lock) {
        if (run == null) {
            queueJob(ExistingWorkPolicy.REPLACE)
        }
    }

    private fun queueJob(policy: ExistingWorkPolicy) {
        if (offline || list.next() == null) return
        val wifi = wifiOnly
        WorkManager.getInstance(app).enqueueUniqueWork(
            WORK,
            policy,
            OneTimeWorkRequestBuilder<DownloadWorker>().setInputData(workDataOf(WIFI_ONLY to wifi))
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(
                        DownloadRequests.networkTypeFor(wifi)
                    ).build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.LINEAR,
                    DownloadRetry.WAIT_SECONDS,
                    TimeUnit.SECONDS
                ).build()
        )
    }

    internal fun begin(wifiOnly: Boolean): Run = Run(wifiOnly).also {
        synchronized(lock) { run = it }
        cleanUp()
    }

    /**
     * The turn of the next song, or null when [of] is over: nothing waits, offline mode is on, or
     * the rule for the network changed. A changed rule needs a new job, because Android holds a job
     * to the rule that it was queued with.
     */
    internal fun nextTurn(of: Run): Turn? = synchronized(lock) {
        finishTurn()
        // What was cancelled or switched before this turn is seen here, so it does not end a wait
        // of this turn.
        nudge.tryReceive()
        val next = if (offline || of.wifiOnly != wifiOnly) null else list.next()
        if (next != null) {
            return Turn(next.track).also {
                turn = it
                it.progress(PartialDownload.progress(app, next.track.id))
            }
        }
        current.value = null
        if (run === of) {
            run = null
            wake()
        }
        null
    }

    /** A song that was cancelled while it ran leaves nothing behind. */
    private fun finishTurn() {
        turn?.takeIf { it.cancelled }?.let { drop(it.track.id) }
        turn = null
    }

    /**
     * The end of [of], also when Android stopped it. Android then starts the job again by itself,
     * under the rule that it was queued with.
     */
    internal fun end(of: Run) = synchronized(lock) {
        finishTurn()
        current.value = null
        if (run === of) {
            run = null
            if (of.wifiOnly != wifiOnly) wake()
        }
    }

    /**
     * Waits before the next try of a song. The wait ends early when the song was cancelled or a
     * switch changed.
     */
    internal suspend fun pause(millis: Long) {
        current.value = null
        withTimeoutOrNull((millis * waitScale).toLong()) { nudge.receive() }
    }

    /** Shortens the waits between the tries in tests. */
    @androidx.annotation.VisibleForTesting
    @Volatile var waitScale = 1.0

    companion object {
        /** The name of the one job that works through the list. */
        const val WORK = "download-queue"
        const val WIFI_ONLY = "wifi_only"
    }
}
