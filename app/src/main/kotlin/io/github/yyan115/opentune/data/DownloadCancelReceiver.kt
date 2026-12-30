package io.github.yyan115.opentune.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Track
import kotlin.concurrent.thread

/** Cancels the download that the notification shows. The downloads behind it go on. */
@UnstableApi
class DownloadCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val trackId = intent.getStringExtra(TRACK_ID) ?: return
        val app = context.applicationContext as OpenTuneApp
        val pending = goAsync()
        val _ = thread(name = "download-cancel") {
            try {
                app.debugLog.add(
                    DebugLog.Category.DL,
                    "download cancelled from the notification",
                    DebugLog.Song(trackId, intent.getStringExtra(TRACK_NAME).orEmpty())
                )
                app.downloads.cancel(trackId)
            } catch (error: SQLiteException) {
                // Nothing catches an error of this thread, and the app would close.
                app.debugLog.fault(
                    Fault.LIBRARY_WRITE_FAILED,
                    "download not cancelled from the notification",
                    error,
                    DebugLog.Song(trackId, "")
                )
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TRACK_ID = "track_id"
        private const val TRACK_NAME = "track_name"
        private const val REQUEST = 2

        /**
         * The notification shows one download at a time, so the intent of the one before is
         * replaced. The listener pressed Cancel, so the broadcast is a foreground one. Android 13
         * and earlier hand the background broadcasts of all apps to their receivers one after
         * another, and a slow receiver of another app held a cancel for half a minute.
         */
        fun intent(context: Context, track: Track): PendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST,
            Intent(context, DownloadCancelReceiver::class.java)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(TRACK_ID, track.id)
                .putExtra(TRACK_NAME, DebugLog.song(track).name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}
