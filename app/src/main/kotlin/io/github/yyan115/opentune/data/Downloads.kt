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
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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

    private val turns = DownloadTurns(object : DownloadTurns.Queue {
        // A changed rule for the network needs a new job, because Android holds a job to the rule
        // that it was queued with.
        override fun next(run: DownloadRun): DownloadTurn? {
            if (offline || run.wifiOnly != wifiOnly) return null
            val aside = run.doubts.songs
            // The second song that is asked in a doubt is any one of the queue.
            val left = if (aside.size > 1) list.waiting() - aside.size else 0
            val skip = if (left > 1) Random.nextInt(left) else 0
            val track = list.next(aside, skip)?.track ?: return null
            return DownloadTurn(track) { current.value = DownloadTransfer(track.id, it) }.also {
                it.progress(PartialDownload.progress(app, track.id))
            }
        }

        override fun remove(trackId: String) {
            list.remove(trackId)
        }

        override fun removeWaiting() = list.removeWaiting()

        override fun drop(trackId: String) = this@Downloads.drop(trackId)

        override fun idle() {
            current.value = null
        }

        override fun startJob(forRoom: Boolean) = queueJob(ExistingWorkPolicy.REPLACE, forRoom)
    })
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
            // as when the data of the system was cleared. A queue that stands still is tried at
            // each start.
            try {
                if (list.held()) {
                    turns.wake()
                } else {
                    val _ = queueJob(ExistingWorkPolicy.KEEP)
                }
            } catch (error: SQLiteException) {
                // Nothing else catches an error here, and the app would close at each start.
                app.debugLog.fault(Fault.LIBRARY_UNREADABLE, "queue of the downloads", error)
            }
            app.settings.state.map {
                Triple(it.offline, it.downloadOnWifi, it.downloadFolder)
            }.distinctUntilChanged().drop(1).collect {
                // A run of now can just hold the queue for the folder of before.
                turns.wake(changed = true)
                turns.nudge()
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
        if (count == 0) {
            // The listener asks again for songs that wait, so a queue that stands still is tried.
            if (list.held()) turns.wake()
            return
        }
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
        turns.wake()
    }

    /** Takes over a download that an earlier version queued as a job of its own. */
    internal fun takeOver(track: Track) {
        if (list.add(listOf(Download(track))) > 0) turns.wake()
    }

    /** Goes on with a queue that waited for a sign-in. */
    fun goOn() {
        val _ = scope.launch { turns.wake(changed = true) }
    }

    /** Cancels the download of a song that waits or runs. Nothing of it stays behind. */
    fun cancel(trackId: String) {
        val held = list.held()
        if (turns.cancel(trackId)) drop(trackId)
        // The reason for which the queue stands still can be about the song that left it.
        if (held && !list.held()) turns.wake()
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
    fun stopAll(): String? = turns.stopAll()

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
            dropKept(turns.current())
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

    /** Removes what the tries of a song that left the queue kept, and forgets how many it had. */
    private fun drop(trackId: String) {
        DownloadRetry.forget(trackId)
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
     * Queues a job when a song waits, and gives its id. A job that is [forRoom] follows a run that
     * found the storage full. Android runs it when its storage is not low any more, and never at
     * once, because a memory card can be full while the storage of the phone is not.
     */
    private fun queueJob(policy: ExistingWorkPolicy, forRoom: Boolean = false): UUID? {
        if (offline || list.next() == null) return null
        val wifi = wifiOnly
        val job = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(WIFI_ONLY to wifi, FOR_ROOM to forRoom))
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(
                    DownloadRequests.networkTypeFor(wifi)
                ).setRequiresStorageNotLow(forRoom).build()
            )
            .setInitialDelay(if (forRoom) DownloadRetry.WAIT_SECONDS else 0, TimeUnit.SECONDS)
            .setBackoffCriteria(
                BackoffPolicy.LINEAR,
                DownloadRetry.WAIT_SECONDS,
                TimeUnit.SECONDS
            ).build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK, policy, job)
        return job.id
    }

    internal fun begin(wifiOnly: Boolean, job: UUID? = null) =
        DownloadRun(wifiOnly, job, list.held()).also {
            // A run that did not begin gets no turn.
            val _ = turns.begin(it)
            cleanUp()
        }

    /**
     * The turn of the next song, or null when [of] is over: nothing waits, offline mode is on, the
     * rule for the network changed, or another job took the place of its job.
     */
    internal fun nextTurn(of: DownloadRun): DownloadTurn? = turns.next(of)

    /** The end of [of], also when Android stopped it. */
    internal fun end(of: DownloadRun, needsRoom: Boolean = false) =
        turns.end(of, needsRoom) { wifiOnly }

    /**
     * Waits before the next try of a song. The wait ends early when the song was cancelled or a
     * switch changed.
     */
    internal suspend fun pause(millis: Long) {
        current.value = null
        turns.pause((millis * waitScale).toLong())
    }

    /** Ends the wait of a song before its next try. */
    internal fun nudge() = turns.nudge()

    /** Shortens the waits between the tries in tests. */
    @androidx.annotation.VisibleForTesting
    @Volatile var waitScale = 1.0

    companion object {
        /** The name of the one job that works through the list. */
        const val WORK = "download-queue"
        const val WIFI_ONLY = "wifi_only"
        const val FOR_ROOM = "for_room"
    }
}
