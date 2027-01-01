package io.github.yyan115.opentune.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteException
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import io.github.yyan115.opentune.MainActivity
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.StreamManifest
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.downloadErrorCode
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * The job that works through the queue of downloads, one song at a time, see [Downloads]. It ends
 * when nothing waits. Android stops it when the network of its rule goes away or its time is up,
 * and starts it again. The song that ran then goes on where it stopped.
 */
@UnstableApi
class DownloadWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    private val app get() = applicationContext as OpenTuneApp
    private var lastProgress = -1

    /** Whether segments of the song were kept from an earlier try. */
    private var resumed = false
    private var lastNotified = 0L
    private var inForeground = false

    // Set when no song can arrive for now, as when the storage of the device is full. The run ends
    // with it, and the songs that wait stay in the queue.
    private var ending: Result? = null

    /** The run of this job with its network, and the song that it works on. */
    private lateinit var run: DownloadRun
    private lateinit var network: DownloadNetwork

    @Volatile private var turn: DownloadTurn? = null

    /** When the run began, whether a part or the whole of a song arrived, and what follows it. */
    private val began = android.os.SystemClock.elapsedRealtime()
    private var advanced = false
    private var arrived = false
    private var next: NextJob? = null

    private val waitedForRoom get() = inputData.getBoolean(Downloads.FOR_ROOM, false)

    /** The runs in a row before this one in which the queue stood still. */
    private val stoodStill get() = inputData.getInt(Downloads.STOOD_STILL, 0) + runAttemptCount

    companion object {
        /**
         * The share of the progress bar that the arrival of the segments takes. The rest is the
         * writing of the file.
         */
        private const val SEGMENT_SHARE = 85

        private const val OPEN_QUEUE_REQUEST = 1
        private const val NOTIFICATION_ID = 2100

        /** The starts of a queue that stands still before its job is replaced by a later one. */
        private const val QUICK_STARTS = 2

        /** Answers that say that the addresses of a stream ran out. */
        private val EXPIRED = setOf(401, 403, 404, 410)

        // A job that replaces another may start while Android still stops the other one. It waits
        // until that one has ended.
        private val runs = Mutex()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Version 0.8.4 and earlier queued one job per song. Such a job moves its song into the
        // list.
        inputData.getString(EarlierDownloads.TRACK)?.let { encoded ->
            app.downloads.takeOver(JsonCodec.decodeTrack(JSONObject(encoded)))
            return@withContext Result.success()
        }
        runs.withLock {
            val wifiOnly = inputData.getBoolean(
                Downloads.WIFI_ONLY,
                app.settings.state.value.downloadOnWifi
            )
            run = app.downloads.begin(wifiOnly, id)
            // Android drops this answer of a job that it replaced, and starts a job again that it
            // kept.
            if (!app.downloads.works(run)) return@withContext Result.retry()
            try {
                DownloadNetwork(app, wifiOnly, ::interrupt).use { workThrough(it) }
            } finally {
                // Android stops a job that waited for room as soon as its storage is low again,
                // long before it is full. After a song arrived, a job without that condition
                // takes its place.
                if (isStopped && arrived && waitedForRoom) {
                    next = NextJob.after(android.os.SystemClock.elapsedRealtime() - began)
                }
                app.downloads.end(run, next)
            }
        }
    }

    /**
     * Downloads one song after another until nothing waits. A run whose network goes away ends with
     * a retry, and the job then waits for a network that fits, as Android would have it wait.
     *
     * WorkManager counts the starts of a job and lets it wait ten seconds more after each retry. A
     * loss of the network is no failure, so a new job without that count takes the place of this
     * one. Two jobs begin ten seconds apart at least. The count goes on for a job that found no
     * network of its rule and for one that Android blocked before anything arrived, because
     * WorkManager can start such a job again and again.
     */
    private suspend fun workThrough(allowed: DownloadNetwork): Result {
        network = allowed
        while (!isStopped && ending == null) {
            val turn = app.downloads.nextTurn(run) ?: break
            if (!allowed.fits()) {
                app.debugLog.add(DebugLog.Category.DL, "downloads paused: ${allowed.missing}")
                if (allowed.went || advanced) {
                    next = NextJob.after(android.os.SystemClock.elapsedRealtime() - began)
                }
                return Result.retry()
            }
            this.turn = turn
            if (!app.downloadFiles.folderReady()) {
                hold(turn.track, DownloadFolderUnavailableException())
            } else if (download(turn)) {
                gotThrough()
            }
        }
        return ending ?: Result.success()
    }

    /** Ends what waits for the network now: the transfer of the song, or its next try. */
    private fun interrupt() {
        turn?.interrupt?.invoke()
        app.downloads.nudge()
    }

    @WritesLog
    private fun note(track: Track, text: String) =
        app.debugLog.add(DebugLog.Category.DL, text, DebugLog.song(track))

    private fun halted(turn: DownloadTurn) =
        isStopped || turn.cancelled || app.settings.state.value.offline || network.lost ||
            keptToWiFiNow()

    /**
     * Whether the listener turned Wi-Fi only on after the job of the run was queued, while the
     * network costs data. The run ends before its next song, and the job after it waits for Wi-Fi.
     */
    private fun keptToWiFiNow() =
        app.settings.state.value.downloadOnWifi && !run.wifiOnly && !network.allows(true)

    /** Called before a request, so that a song that was stopped makes no further one. */
    private fun goOn(turn: DownloadTurn) {
        if (halted(turn)) throw InterruptedIOException("Download paused")
    }

    /** Downloads the song of [turn] and says whether it arrived. */
    private suspend fun download(turn: DownloadTurn): Boolean {
        val track = turn.track
        // The song may have arrived another way while it waited.
        if (track.onDevice || app.library.get(track.id)?.onDevice == true) {
            app.downloads.list.remove(track.id)
            return false
        }
        val partial = PartialDownload(app, track.id)
        lastProgress = -1
        // The notification of this song starts with enterForeground, so the progress before that
        // has none to update.
        inForeground = false
        progress(turn, PartialDownload.progress(app, track.id))
        var stored: DownloadFiles.Stored? = null
        var saved = false
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            enterForeground(track)
            val (file, quality) = fetch(turn, partial) ?: fileOfSegments(turn, partial)
            stored = file
            if (!turn.commit()) throw InterruptedIOException("Download cancelled")
            app.downloads.saveFinished(
                track.copy(localUri = file.uri.toString(), quality = quality),
                file
            )
            saved = true
            afterSave(turn, partial, started)
        } catch (error: Exception) {
            // A file in the download folder is only kept once it is whole, and it is removed only
            // while its song is not saved. What arrived from TIDAL is kept for the next try.
            if (!saved) stored?.let { discard(track, it) }
            brokeOff(turn, error)
        }
        return saved
    }

    /** The file that a song became, with the format of its audio as TIDAL named it. */
    private data class Fetched(val file: DownloadFiles.Stored, val quality: String)

    /**
     * Fetches the song of [turn] from TIDAL. A song that arrives in segments gives null, and its
     * segments are in the store of the app then.
     */
    private suspend fun fetch(turn: DownloadTurn, partial: PartialDownload): Fetched? {
        val track = turn.track
        val wanted = app.settings.state.value.quality
        resumed = partial.hasSegments(wanted.name)
        if (!resumed) {
            partial.dropSegments()
            val stream = freshStream(track, wanted, partial)
            if (stream.dashManifest == null) {
                return Fetched(downloadFile(turn, stream, partial), stream.qualityLabel)
            }
            downloadSegments(turn, stream)
            return null
        }
        // The segments of an earlier try are kept with the description of their stream, so that
        // the download goes on with them.
        val earlier = app.sources.readOffline(track.id)
        note(
            track,
            "download resumed at $lastProgress%: segments of the earlier try, ${earlier.qualityLabel}"
        )
        try {
            downloadSegments(turn, earlier)
        } catch (error: androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            if (error.responseCode !in EXPIRED) throw error
            // The addresses of the earlier try ran out. The download starts again with new ones.
            return fetchAnew(turn, partial, "earlier addresses expired, HTTP ${error.responseCode}")
        }
        return null
    }

    /** Drops the segments that were kept and fetches the song as [fetch] does, because of [why]. */
    @WritesLog
    private suspend fun fetchAnew(
        turn: DownloadTurn,
        partial: PartialDownload,
        why: String
    ): Fetched? {
        note(turn.track, "download restarted: $why")
        partial.dropSegments()
        lastProgress = -1
        progress(turn, 0)
        return fetch(turn, partial)
    }

    /**
     * Makes the file of the segments of the song. Segments that cannot become one are the fault of
     * the song and not of the connection. When an earlier try kept some of them, they are fetched
     * once more, because the fault can lie in what was kept. Then the song has failed.
     */
    private suspend fun fileOfSegments(turn: DownloadTurn, partial: PartialDownload): Fetched =
        try {
            joinSegments(turn)
        } catch (error: UnusableSegmentsException) {
            if (!resumed) throw error
            fetchAnew(turn, partial, "the segments make no file, ${DebugLog.describe(error)}")
                ?: joinSegments(turn)
        }

    /** Makes one tagged file in the download folder of the segments of the song. */
    private suspend fun joinSegments(turn: DownloadTurn): Fetched {
        val track = turn.track
        val stream = app.sources.readOffline(track.id)
        val spec = app.exporter.spec(track, stream)
        goOn(turn)
        val cover = app.exporter.cover(track)
        val made = app.downloadFiles.create(track.id, spec.fileName, spec.mimeType) { file ->
            val output = WatchedOutput(file)
            try {
                app.exporter.writeDash(track, output, cover) { percent ->
                    progress(turn, SEGMENT_SHARE + percent * (100 - SEGMENT_SHARE) / 100)
                }
            } catch (error: IOException) {
                // A storage that fails is not the fault of the song. An error of a write goes the
                // way that it goes for a song that arrives as one file.
                throw output.failure
                    ?: error.takeIf(DownloadRetry::storageFailed)
                    ?: UnusableSegmentsException(error)
            }
        }
        return Fetched(made, stream.qualityLabel)
    }

    /** Decides what becomes of a song whose try ended with [error]. */
    @WritesLog
    private suspend fun brokeOff(turn: DownloadTurn, error: Exception) {
        val track = turn.track
        if (turn.cancelled) return
        if (isStopped || !currentCoroutineContext().isActive) {
            val reason = if (android.os.Build.VERSION.SDK_INT >= 31) {
                ": stop reason $stopReason"
            } else {
                ""
            }
            note(
                track,
                "download stopped by Android at $lastProgress%, kept for the next try$reason"
            )
            throw error
        }
        if (app.settings.state.value.offline) {
            note(track, "download paused at $lastProgress%: offline mode on")
            return
        }
        // A network that went away says nothing about the song, so it takes no try from it.
        if (network.lost || !network.fits()) {
            note(track, "download paused at $lastProgress%: ${network.missing}")
            return
        }
        if (keptToWiFiNow()) {
            note(track, "download paused at $lastProgress%: Wi-Fi only was turned on")
            return
        }
        if (error is kotlinx.coroutines.CancellationException) throw error
        when {
            DownloadRetry.needsSignIn(error) -> hold(track, error, Result.success())

            DownloadRetry.storageRefuses(error) -> waitForRoom(track, error)

            // The folder went away after the song was fetched. What arrived is kept.
            !app.downloadFiles.folderReady() ->
                hold(track, DownloadFolderUnavailableException(error))

            DownloadRetry.passes(error) || DownloadRetry.refused(error) -> doubt(turn, error)

            else -> fail(track, error, lastProgress)
        }
    }

    /**
     * A failure that can pass, or that can be about every song. A lost connection is not the end of
     * a download: the song keeps its place and runs again after a wait. A song without a try left
     * is set aside, and [DownloadDoubts] says how the run goes on. While the queue stands still,
     * one try is enough to see that it still does.
     */
    private suspend fun doubt(turn: DownloadTurn, error: Exception) {
        val track = turn.track
        val refused = DownloadRetry.refused(error)
        val first = run.doubts.songs.isEmpty()
        if (!refused && first && !run.held) {
            DownloadRetry.waitForAnother(track.id, serverWait(error))?.let { wait ->
                note(
                    track,
                    "download interrupted at $lastProgress%: ${error.javaClass.simpleName}, retrying from there"
                )
                app.downloads.pause(wait)
                return
            }
        }
        if (run.doubts.songs.size <= DownloadDoubts.OTHERS_ASKED) {
            note(track, "download set aside at $lastProgress%: ${downloadErrorCode(error)}")
        }
        val doubt =
            DownloadDoubts.Doubt(track, error, lastProgress, refused, first && !run.held)
        val next = app.downloads.setAside(run, doubt) ?: return
        // A server that asked for a wait gets no request for another song before it either.
        serverWait(error)?.let { asked -> app.downloads.pause(RetryBackoff.wait(0, asked)) }
        when (next) {
            DownloadDoubts.Next.ASK_ANOTHER -> Unit
            DownloadDoubts.Next.ALL_FAILED -> settle()
            DownloadDoubts.Next.HOLD -> run.doubts.first?.let { hold(it.track, it.error) }
        }
    }

    /** Marks the songs that were set aside as failed when they had what they could have. */
    private fun settle() = run.doubts.settle().forEach { doubt ->
        // A song that was cancelled meanwhile is not in the queue any more.
        if (app.downloads.list.waits(doubt.track.id)) {
            fail(doubt.track, doubt.error, doubt.percent)
        }
    }

    /** A song arrived, so TIDAL gives songs, and what did not arrive before it failed by itself. */
    private fun gotThrough() {
        arrived = true
        DownloadRetry.forgetAll()
        val asked = run.held || run.doubts.first != null
        settle()
        if (asked) {
            app.downloads.list.release()
            run.held = false
        }
    }

    /**
     * Ends the run, because the storage takes nothing now. What arrived of the song is kept. The
     * job of now can start again at any time, so another one that waits for room follows it, and
     * that one comes back after longer and longer waits.
     */
    private fun waitForRoom(track: Track, error: Exception) {
        if (arrived || !waitedForRoom) {
            next = NextJob.after(0, needsRoom = true)
        }
        hold(track, error)
    }

    /**
     * The job that takes the place of this one while the queue stands still. After a song arrived
     * the waits begin anew. A job that asks for another start waits ten seconds more each time, so
     * after a few starts a job with a wait that doubles takes its place.
     */
    private fun following(): NextJob? = when {
        arrived -> NextJob.after(0)
        stoodStill >= QUICK_STARTS -> NextJob.standingStill(stoodStill, waitedForRoom)
        else -> null
    }

    /**
     * Ends the run with [result]. The songs keep waiting, and the reason shows with [track]. The
     * wait before the next try grows with each try, and it begins anew after a song has arrived.
     */
    private fun hold(track: Track, error: Exception, result: Result = Result.retry()) {
        ending = result
        if (result == Result.retry() && next == null) next = following()
        DownloadRetry.forgetAll()
        app.debugLog.add(
            DebugLog.Category.DL,
            "downloads stand still: ${downloadErrorCode(error)}, ${DebugLog.describe(error)}, " +
                "${run.doubts.songs.size} songs asked"
        )
        try {
            app.downloads.list.hold(track.id, downloadErrorCode(error))
        } catch (failed: SQLiteException) {
            // A full storage takes no change of the library either. The songs then wait without
            // a reason.
            app.debugLog.fault(Fault.LIBRARY_WRITE_FAILED, "reason of the downloads", failed)
        }
    }

    /** Marks the song as failed and removes what its tries kept. */
    private fun fail(track: Track, error: Exception, percent: Int) {
        DownloadRetry.forget(track.id)
        app.debugLog.fault(
            Fault.DOWNLOAD_FAILED,
            "${downloadErrorCode(error)} at $percent%",
            error,
            DebugLog.song(track)
        )
        dropParts(track, PartialDownload(app, track.id))
        app.downloads.list.fail(track.id, downloadErrorCode(error))
    }

    private fun dropParts(track: Track, partial: PartialDownload) {
        try {
            partial.drop()
        } catch (error: Exception) {
            app.debugLog.fault(
                Fault.FILE_DELETE_FAILED,
                "partial download",
                error,
                DebugLog.song(track)
            )
        }
    }

    /**
     * What follows the save of the song. The song is saved and its file stays, so a failure here is
     * a leftover that the next run removes, and never a failed download.
     */
    private fun afterSave(turn: DownloadTurn, partial: PartialDownload, started: Long) {
        val track = turn.track
        // The file is complete, so what the tries kept is not needed any more.
        dropParts(track, partial)
        progress(turn, 100)
        DownloadRetry.forget(track.id)
        note(
            track,
            "download saved after ${(android.os.SystemClock.elapsedRealtime() - started) / 1000} s"
        )
    }

    private fun discard(track: Track, file: DownloadFiles.Stored) =
        app.downloads.unsaved.discard(UnsavedFiles.Entry(track.id, file.uri.toString()))

    /**
     * Asks TIDAL for the stream of [track]. A stream in segments is described on the device at
     * once, so that an interrupted try can go on with it.
     */
    private suspend fun freshStream(
        track: Track,
        wanted: io.github.yyan115.opentune.core.AudioQuality,
        partial: PartialDownload
    ): io.github.yyan115.opentune.core.StreamInfo {
        val stream = app.tidal.stream(track.id, wanted)
        note(
            track,
            "download started: asked ${DebugReport.quality(wanted)}, got ${stream.qualityLabel}"
        )
        if (stream.dashManifest != null) {
            partial.dropPart()
            app.sources.saveOffline(track.id, stream, requested = wanted.name)
        }
        return stream
    }

    /**
     * Fetches the segments of a stream into the store of the app. Segments that an earlier try
     * fetched are not fetched again.
     */
    private fun downloadSegments(
        turn: DownloadTurn,
        stream: io.github.yyan115.opentune.core.StreamInfo
    ) {
        // The segments arrive first, which is most of the work. Then they become one tagged audio
        // file in the download folder.
        val item = MediaItem.Builder().setUri(
            app.sources.manifestUri(stream)
        ).setMimeType(MimeTypes.APPLICATION_MPD).build()
        val downloader = DashDownloader.Factory(app.sources.downloadSource()).setExecutor(
            java.util.concurrent.Executor { it.run() }
        ).create(item)
        turn.interrupt = downloader::cancel
        try {
            goOn(turn)
            downloader.download { _, _, percent ->
                if (halted(turn)) throw InterruptedIOException("Download paused")
                progress(turn, (percent * SEGMENT_SHARE / 100).toInt())
            }
        } finally {
            turn.interrupt = null
            if (isStopped) downloader.cancel()
            // A cancelled download interrupts this thread, and the next song runs on it.
            Thread.interrupted()
        }
    }

    /**
     * Fetches a song that TIDAL sends as one file and keeps it in the download folder. A part that
     * an earlier try fetched for the same quality is kept, and the rest is asked for with a range.
     * A server that answers with the whole file, or a part that does not fit the file, starts over.
     */
    private suspend fun downloadFile(
        turn: DownloadTurn,
        stream: io.github.yyan115.opentune.core.StreamInfo,
        partial: PartialDownload
    ): DownloadFiles.Stored {
        val track = turn.track
        val url = requireNotNull(stream.uri)
        StreamManifest.requireHttps(url)
        val part = partial.part
        goOn(turn)
        val _ = io.github.yyan115.opentune.core.RangedDownload(app.http).fetch(
            url,
            part,
            stream.qualityLabel,
            partial.partOf(),
            partial::describePart,
            { note(track, it) },
            { halted(turn) }
        ) { written, total ->
            if (total > 0) {
                progress(turn, (written * SEGMENT_SHARE / total).toInt())
            }
        }
        val header = ByteArray(4)
        val read = part.inputStream().use { it.read(header) }
        val flac = read == header.size && header.contentEquals("fLaC".toByteArray())
        // The part stays until the song is saved, so that a stop before that costs no second
        // transfer.
        return app.downloadFiles.create(
            track.id,
            app.exporter.fileName(track, if (flac) "flac" else "m4a"),
            if (flac) "audio/flac" else "audio/mp4"
        ) { output -> part.inputStream().use { it.copyTo(output) } }
    }

    /**
     * Shows the download as the notification of a foreground service. Android 12 and later refuse
     * that for work that starts while the app is in the background, such as a download that waited
     * for Wi-Fi. The download then runs without a notification.
     */
    private suspend fun enterForeground(track: Track) {
        inForeground = try {
            setForeground(notification(track, 0))
            true
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            app.debugLog.add(
                DebugLog.Category.DL,
                "download runs without a notification: ${DebugLog.describe(error)}"
            )
            false
        }
    }

    private fun progress(turn: DownloadTurn, value: Int) {
        val percent = value.coerceIn(0, 100)
        if (percent > lastProgress) {
            // The first percent of a song is what an earlier try kept.
            if (lastProgress >= 0) advanced = true
            lastProgress = percent
            turn.progress(percent)
            // The percentage outlives the try, so that the queue shows it while the download waits
            // for the next one.
            if (percent < 100) PartialDownload.keepProgress(app, turn.track.id, percent)
            // The notification follows the download. Android drops updates that come too fast, so
            // it changes about once a second.
            val now = android.os.SystemClock.elapsedRealtime()
            if (inForeground && (percent == 100 || now - lastNotified >= 900)) {
                lastNotified = now
                setForegroundAsync(notification(turn.track, percent))
            }
        }
    }

    // The intent looks like the one of the launcher, so it reaches the app that is open and leaves
    // it what it was started as. The request code sets it apart from the ones that open the app
    // from the player, which lead to the app and not to the queue.
    private fun openQueue(): PendingIntent = PendingIntent.getActivity(
        applicationContext,
        OPEN_QUEUE_REQUEST,
        Intent(
            applicationContext,
            MainActivity::class.java
        ).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .putExtra(MainActivity.EXTRA_DOWNLOAD_QUEUE, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    override suspend fun getForegroundInfo(): ForegroundInfo = notification(null, 0)

    private fun notification(track: Track?, percent: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                "downloads",
                applicationContext.getString(R.string.download_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val notification = Notification.Builder(
            applicationContext,
            "downloads"
        ).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(
                track?.title?.ifBlank { null }
                    ?: applicationContext.getString(R.string.download_preparing)
            ).setContentText(
                if (percent > 0) {
                    applicationContext.getString(R.string.download_notification_progress, percent)
                } else {
                    applicationContext.getString(R.string.download_notification_text)
                }
            )
            .setProgress(
                100,
                percent,
                percent == 0
            ).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(openQueue())
            .apply {
                if (track != null) {
                    addAction(
                        Notification.Action.Builder(
                            android.graphics.drawable.Icon.createWithResource(
                                applicationContext,
                                R.drawable.ic_notification
                            ),
                            applicationContext.getString(R.string.download_cancel),
                            DownloadCancelReceiver.intent(applicationContext, track)
                        ).build()
                    )
                }
            }.build()
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }
}
