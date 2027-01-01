package io.github.yyan115.opentune.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import androidx.media3.common.util.UnstableApi
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.capabilitiesOf
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Moves downloads that an earlier version kept as segments in the private storage of the app into
 * the download folder, one tagged file for each track. The segments stay until the file is written
 * and can be read, so a track that fails to move keeps playing as before. The cover for the tags of
 * a file comes over the network, so a move follows the rules of downloads.
 */
@UnstableApi
class DownloadMigration(private val app: OpenTuneApp) {
    /** The downloads that are still kept as segments. */
    fun pending(): List<Track> = app.library.localTracks().filter {
        it.localUri?.startsWith("opentune-offline:") == true
    }

    /**
     * Whether [track] can move now. Its cover may be fetched only over a network that a download
     * may use, and not in offline mode. A song without a cover to fetch moves at any time.
     */
    fun mayMove(track: Track): Boolean {
        if (track.artwork?.startsWith("https://") != true) return true
        val settings = app.settings.state.value
        val network = app.getSystemService(ConnectivityManager::class.java)
        return !settings.offline && DownloadRequests.allows(
            network.capabilitiesOf(network.activeNetwork),
            settings.downloadOnWifi
        )
    }

    /**
     * Moves one download. A failure leaves the download, its segments and the library as they were.
     */
    suspend fun move(track: Track) {
        // The percentage tells that something is kept for the song. If the app is stopped after the
        // song was saved with its new file, the next start removes the segments.
        PartialDownload.keepProgress(app, track.id, 0)
        try {
            write(track)
        } catch (error: Exception) {
            PartialDownload.forgetProgress(app, track.id)
            throw error
        }
        runCatching { PartialDownload(app, track.id).drop() }.onFailure {
            app.debugLog.fault(
                Fault.FILE_DELETE_FAILED,
                "segments of a moved download",
                it,
                DebugLog.song(track)
            )
        }
    }

    /** Writes the segments of the download into a file and saves the song with it. */
    private suspend fun write(track: Track) {
        val stream = app.sources.readOffline(track.id)
        val spec = app.exporter.spec(track, stream)
        val cover = app.exporter.cover(track)
        val stored = app.downloadFiles.create(track.id, spec.fileName, spec.mimeType) { output ->
            app.exporter.writeDash(track, output, cover)
        }
        val entry = UnsavedFiles.Entry(track.id, stored.uri.toString())
        try {
            if (!app.downloadFiles.readable(stored.uri)) {
                throw IOException("The audio file could not be read after it was written.")
            }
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
    }

    /**
     * Moves every pending download that may move now and returns how many moved. [onProgress] gets
     * the number of the download in work and the total.
     */
    suspend fun moveAll(onProgress: suspend (Int, Int) -> Unit = { _, _ -> }): Int {
        val pending = pending()
        var moved = 0
        pending.forEachIndexed { index, track ->
            if (!mayMove(track)) return@forEachIndexed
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
        val migration = DownloadMigration(app)
        val _ = migration.moveAll(::show)
        // A song that waits for a network of the rules of downloads is moved later.
        if (migration.pending().all(migration::mayMove)) Result.success() else Result.retry()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = notification(0, 0)

    /**
     * Shows how far the moving came. Android 12 and later refuse the notification of a job that
     * starts while the app is in the background, and the songs move all the same.
     */
    private suspend fun show(position: Int, total: Int) {
        try {
            setForeground(notification(position, total))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            app.debugLog.add(
                DebugLog.Category.DL,
                "downloads move without a notification: ${DebugLog.describe(error)}"
            )
        }
    }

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

    companion object {
        /**
         * Queues the job for a network that downloads may use. It takes the place of an earlier
         * job, which can wait for the network of another setting.
         */
        fun queue(app: OpenTuneApp) {
            val network = DownloadRequests.networkTypeFor(app.settings.state.value.downloadOnWifi)
            WorkManager.getInstance(app).enqueueUniqueWork(
                "migrate-downloads",
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<MigrateDownloadsWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                    .build()
            )
        }
    }
}
