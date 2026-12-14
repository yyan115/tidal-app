package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.downloadErrorCode
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.MainActivity
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.StreamManifest
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.AudioSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

@UnstableApi
class DownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val app get() = applicationContext as OpenTuneApp
    private var lastProgress = -1
    private var title = ""
    private var lastNotified = 0L
    private var inForeground = false
    private var currentTrack: String? = null

    companion object {
        /** The share of the progress bar that the arrival of the segments takes. The rest is the writing of the file. */
        private const val SEGMENT_SHARE = 85

        private const val OPEN_QUEUE_REQUEST = 1

        /** The key of the progress data that says a download waits for its turn. */
        const val WAITING = "waiting"

        /** Answers that say that the addresses of a stream ran out. */
        private val EXPIRED = setOf(401, 403, 404, 410)

        // WorkManager starts every download that it may run. They wait for the ones that were queued before them, and only one transfers at a time.
        private val transfer = Mutex()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val encoded = inputData.getString("track") ?: return@withContext Result.failure()
        val track = JsonCodec.decodeTrack(JSONObject(encoded))
        title = track.title
        if (track.onDevice || app.library.get(track.id)?.onDevice == true) return@withContext Result.success()
        if (app.settings.state.value.offline) { note(track, "download waiting: offline mode on"); return@withContext Result.retry() }
        // A download that stopped before shows how far it came while it waits for its turn.
        setProgress(workDataOf(WAITING to true, "progress" to PartialDownload.progress(app, track.id)))
        waitForTurn()
        transfer.withLock { download(track) }
    }

    @WritesLog
    private fun note(track: Track, text: String) = app.debugLog.add(DebugLog.Category.DL, text, DebugLog.song(track))

    /** Waits until every download that was queued before this one is finished. */
    private suspend fun waitForTurn() {
        val me = DownloadOrder.Entry(id.toString(), DownloadOrder.orderOf(tags) ?: Long.MAX_VALUE, active = true)
        WorkManager.getInstance(applicationContext).getWorkInfosByTagFlow("audio-download").first { infos ->
            val all = infos.map { DownloadOrder.Entry(it.id.toString(), DownloadOrder.orderOf(it.tags) ?: Long.MAX_VALUE, active = !it.state.isFinished) }
            DownloadOrder.waitsFor(me, all).isEmpty()
        }
    }

    private suspend fun download(track: Track): Result {
        val partial = PartialDownload(app, track.id)
        currentTrack = track.id
        progress(PartialDownload.progress(app, track.id))
        var stored: DownloadFiles.Stored? = null
        val started = android.os.SystemClock.elapsedRealtime()
        return try {
            enterForeground(track.title)
            val wanted = app.settings.state.value.quality
            if (partial.hasSegments(wanted.name)) {
                // The segments of an earlier try are kept with the description of their stream, so that the download goes on with them.
                val earlier = app.sources.readOffline(track.id)
                note(track, "download resumed at $lastProgress%: segments of the earlier try, ${earlier.qualityLabel}")
                try { downloadSegments(track, earlier) } catch (error: androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                    if (error.responseCode !in EXPIRED) throw error
                    // The addresses of the earlier try ran out. The download starts again with new ones.
                    note(track, "download restarted: earlier addresses expired, HTTP ${error.responseCode}")
                    partial.dropSegments(); lastProgress = -1; progress(0)
                    downloadSegments(track, freshStream(track, wanted, partial))
                }
            } else {
                partial.dropSegments()
                val stream = freshStream(track, wanted, partial)
                if (stream.dashManifest != null) downloadSegments(track, stream) else stored = downloadFile(track, stream, partial)
            }
            if (stored == null) {
                val stream = app.sources.readOffline(track.id)
                val spec = app.exporter.spec(track, stream)
                val cover = if (spec.mimeType == "audio/flac") app.exporter.cover(track) else null
                stored = app.downloadFiles.create(spec.fileName, spec.mimeType) { output ->
                    app.exporter.writeDash(track, output, cover) { percent -> progress(SEGMENT_SHARE + percent * (100 - SEGMENT_SHARE) / 100) }
                }
            }
            val file = checkNotNull(stored)
            val quality = if (app.sources.offlineFile(track.id).exists()) app.sources.readOffline(track.id).qualityLabel else track.quality
            app.library.save(track.copy(localUri = file.uri.toString(), quality = quality))
            app.library.recordDownloadFile(file.key, track.id)
            // The file is complete, so what the tries kept is not needed any more.
            partial.drop()
            progress(100)
            DownloadRetry.forget(id)
            note(track, "download saved after ${(android.os.SystemClock.elapsedRealtime() - started) / 1000} s")
            Result.success()
        } catch (error: Exception) {
            // A file in the download folder is only kept once it is whole. What arrived from TIDAL is kept for the next try.
            stored?.let { runCatching { app.downloadFiles.delete(it.uri) }.onFailure { failed -> app.debugLog.fault(Fault.FILE_DELETE_FAILED, "unfinished download file", failed, DebugLog.song(track)) } }
            if (isStopped) {
                note(track, "download stopped by Android at $lastProgress%, kept for the next try" + if (android.os.Build.VERSION.SDK_INT >= 31) ": stop reason $stopReason" else "")
                throw error
            }
            if (app.settings.state.value.offline) { note(track, "download paused at $lastProgress%: offline mode on"); return Result.retry() }
            // A lost connection is not the end of a download. Android runs the work again, and only while the network of its rule is there.
            if (DownloadRetry.passes(error) && DownloadRetry.another(id)) {
                note(track, "download interrupted at $lastProgress%: ${error.javaClass.simpleName}, retrying from there")
                return Result.retry()
            }
            DownloadRetry.forget(id)
            app.debugLog.fault(Fault.DOWNLOAD_FAILED, "${downloadErrorCode(error)} at $lastProgress%", error, DebugLog.song(track))
            runCatching { partial.drop() }.onFailure { app.debugLog.fault(Fault.FILE_DELETE_FAILED, "partial download", it, DebugLog.song(track)) }
            Result.failure(workDataOf("error" to downloadErrorCode(error)))
        }
    }

    /** Asks TIDAL for the stream of [track]. A stream in segments is described on the device at once, so that an interrupted try can go on with it. */
    private suspend fun freshStream(track: Track, wanted: io.github.yyan115.opentune.core.AudioQuality, partial: PartialDownload): io.github.yyan115.opentune.core.StreamInfo {
        val stream = app.tidal.stream(track.id, wanted)
        note(track, "download started: asked ${DebugReport.quality(wanted)}, got ${stream.qualityLabel}")
        if (stream.dashManifest != null) { partial.dropPart(); app.sources.saveOffline(track.id, stream, requested = wanted.name) }
        return stream
    }

    /** Fetches the segments of a stream into the store of the app. Segments that an earlier try fetched are not fetched again. */
    private fun downloadSegments(track: Track, stream: io.github.yyan115.opentune.core.StreamInfo) {
        // The segments arrive first, which is most of the work. Then they become one tagged audio file in the download folder.
        val item = MediaItem.Builder().setUri(app.sources.manifestUri(stream)).setMimeType(MimeTypes.APPLICATION_MPD).build()
        val downloader = DashDownloader.Factory(app.sources.downloadSource()).setExecutor(java.util.concurrent.Executor { it.run() }).create(item)
        try {
            downloader.download { _, _, percent ->
                if (isStopped || app.settings.state.value.offline) throw InterruptedIOException("Download paused")
                progress((percent * SEGMENT_SHARE / 100).toInt())
            }
        } finally { if (isStopped) downloader.cancel() }
    }

    /**
     * Fetches a song that TIDAL sends as one file and keeps it in the download folder. A part that an earlier try fetched for the same quality is
     * kept, and the rest is asked for with a range. A server that answers with the whole file, or a part that does not fit the file, starts over.
     */
    private suspend fun downloadFile(track: Track, stream: io.github.yyan115.opentune.core.StreamInfo, partial: PartialDownload): DownloadFiles.Stored {
        val url = requireNotNull(stream.uri)
        StreamManifest.requireHttps(url)
        val part = partial.part
        io.github.yyan115.opentune.core.RangedDownload(app.http).fetch(url, part, stream.qualityLabel, partial.partOf(), partial::describePart,
            { note(track, it) }, { isStopped || app.settings.state.value.offline }) { written, total -> if (total > 0) progress((written * SEGMENT_SHARE / total).toInt()) }
        val header = ByteArray(4).also { bytes -> part.inputStream().use { it.read(bytes) } }
        val flac = header.contentEquals("fLaC".toByteArray())
        val stored = app.downloadFiles.create(app.exporter.fileName(track, if (flac) "flac" else "m4a"), if (flac) "audio/flac" else "audio/mp4") { output -> part.inputStream().use { it.copyTo(output) } }
        partial.dropPart()
        return stored
    }

    /**
     * Shows the download as the notification of a foreground service. Android 12 and later refuse that for work that starts
     * while the app is in the background, such as a download that waited for Wi-Fi. The download then runs without a notification.
     */
    private suspend fun enterForeground(title: String) {
        inForeground = try { setForeground(notification(title, 0)); true }
        catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) { app.debugLog.add(DebugLog.Category.DL, "download runs without a notification: ${DebugLog.describe(error)}"); false }
    }

    private fun progress(value: Int) {
        val percent = value.coerceIn(0, 100)
        if (percent > lastProgress) {
            lastProgress = percent
            setProgressAsync(workDataOf("progress" to percent))
            // The percentage outlives the try, so that the queue shows it while the download waits for the next one.
            currentTrack?.let { if (percent < 100) PartialDownload.keepProgress(app, it, percent) }
            // The notification follows the download. Android drops updates that come too fast, so it changes about once a second.
            val now = android.os.SystemClock.elapsedRealtime()
            if (inForeground && (percent == 100 || now - lastNotified >= 900)) { lastNotified = now; setForegroundAsync(notification(title.ifBlank { applicationContext.getString(R.string.download_preparing) }, percent)) }
        }
    }

    // The intent looks like the one of the launcher, so it reaches the app that is open and leaves it what it was started as. The request code
    // sets it apart from the ones that open the app from the player, which lead to the app and not to the queue.
    private fun openQueue(): PendingIntent = PendingIntent.getActivity(applicationContext, OPEN_QUEUE_REQUEST,
        Intent(applicationContext, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .putExtra(MainActivity.EXTRA_DOWNLOAD_QUEUE, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    override suspend fun getForegroundInfo(): ForegroundInfo = notification(applicationContext.getString(R.string.download_preparing), 0)
    private fun notification(title: String, percent: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("downloads", applicationContext.getString(R.string.download_channel), NotificationManager.IMPORTANCE_LOW))
        val cancel = androidx.work.WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val notification = Notification.Builder(applicationContext, "downloads").setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(if (percent > 0) applicationContext.getString(R.string.download_notification_progress, percent) else applicationContext.getString(R.string.download_notification_text))
            .setProgress(100, percent, percent == 0).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(openQueue())
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(applicationContext, R.drawable.ic_notification), applicationContext.getString(R.string.download_cancel), cancel).build()).build()
        val notificationId = 2100 + (id.hashCode() and 1023)
        return ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
