package io.github.yyan115.opentune.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.media3.common.util.UnstableApi
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Moves downloads that an earlier version kept as segments in the private storage of the app into
 * the download folder, one tagged file for each track. The segments stay until the file is written
 * and can be read, so a track that fails to move keeps playing as before.
 */
@UnstableApi
class DownloadMigration(private val app: OpenTuneApp) {
    /** The downloads that are still kept as segments. */
    fun pending(): List<Track> = app.library.localTracks().filter {
        it.localUri?.startsWith("opentune-offline:") == true
    }

    /**
     * Moves one download. A failure leaves the download, its segments and the library as they were.
     */
    suspend fun move(track: Track) {
        val stream = app.sources.readOffline(track.id)
        val spec = app.exporter.spec(track, stream)
        val cover = if (spec.mimeType == "audio/flac") app.exporter.cover(track) else null
        val stored = app.downloadFiles.create(spec.fileName, spec.mimeType) { output ->
            app.exporter.writeDash(track, output, cover)
        }
        if (!app.downloadFiles.readable(stored.uri)) {
            app.downloadFiles.delete(stored.uri)
            throw IOException("The audio file could not be read after it was written.")
        }
        val entry = UnsavedFiles.Entry(track.id, stored.uri.toString())
        app.downloads.unsaved.add(entry)
        try {
            app.library.saveDownload(
                (app.library.get(track.id) ?: track).copy(localUri = stored.uri.toString()),
                stored.key
            )
        } catch (error: Exception) {
            // The song is not saved, so the file goes and the download stays as it was.
            app.downloads.unsaved.discard(entry)
            throw error
        }
        app.downloads.unsaved.saved(entry)
        runCatching { app.sources.removeOffline(track.id) }.onFailure {
            app.debugLog.fault(
                Fault.FILE_DELETE_FAILED,
                "segments of a moved download",
                it,
                DebugLog.song(track)
            )
        }
    }

    /**
     * Moves every pending download and returns how many moved. [onProgress] gets the number of the
     * download in work and the total.
     */
    suspend fun moveAll(onProgress: suspend (Int, Int) -> Unit = { _, _ -> }): Int {
        val pending = pending()
        var moved = 0
        pending.forEachIndexed { index, track ->
            onProgress(index + 1, pending.size)
            try {
                move(track)
                moved++
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(Fault.DOWNLOAD_MOVE_FAILED, null, error, DebugLog.song(track))
            }
        }
        return moved
    }
}

/** Runs [DownloadMigration] in the background with a notification that shows its progress. */
@UnstableApi
class MigrateDownloadsWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    private val app get() = applicationContext as OpenTuneApp

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        DownloadMigration(app).moveAll { position, total ->
            setForeground(notification(position, total))
        }
        Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = notification(0, 0)

    private fun notification(position: Int, total: Int): ForegroundInfo {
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
            .setContentTitle(applicationContext.getString(R.string.migrate_title)).setContentText(
                if (total > 0) {
                    applicationContext.getString(R.string.migrate_text, position, total)
                } else {
                    null
                }
            )
            .setProgress(total, position, total == 0).setOngoing(
                true
            ).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS).build()
        return ForegroundInfo(2090, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
