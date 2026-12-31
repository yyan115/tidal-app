package io.github.yyan115.opentune.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.view.KeyEvent
import android.widget.RemoteViews
import io.github.yyan115.opentune.MainActivity
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.wellFormed
import java.io.File

/**
 * What the home screen widget shows. The playback service writes it, and the widget only reads it.
 */
object WidgetState {
    private const val FILE = "widget"

    // The cover is written in the background while the widget is drawn on the main thread.
    private val cover = Any()
    private fun preferences(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun artwork(context: Context) = File(context.filesDir, "widget-artwork.png")

    data class Snapshot(val title: String, val artist: String, val playing: Boolean)

    fun read(context: Context): Snapshot? = preferences(context).let { values ->
        values.getString("title", null)?.let {
            Snapshot(
                it,
                values.getString("artist", "").orEmpty(),
                values.getBoolean("playing", false)
            )
        }
    }

    fun write(context: Context, snapshot: Snapshot?) {
        preferences(context).edit().apply {
            if (snapshot == null) {
                clear()
            } else {
                putString("title", snapshot.title.wellFormed())
                putString("artist", snapshot.artist.wellFormed())
                putBoolean("playing", snapshot.playing)
            }
        }.apply()
    }

    /** Whether the widget names one of [songs], by its title and artist. */
    fun shows(context: Context, songs: List<Track>): Boolean {
        val shown = read(context) ?: return false
        return songs.any {
            it.title.wellFormed() == shown.title && it.artist.wellFormed() == shown.artist
        }
    }

    /** Removes the song and its cover, on any thread. */
    fun clear(context: Context) {
        write(context, null)
        // There is no file when the song had no cover.
        val _ = artwork(context).delete()
    }

    /** Saves a small copy of the cover, or removes it when the track has none. */
    fun saveArtwork(context: Context, bytes: ByteArray?) {
        val target = artwork(context)
        if (bytes == null) {
            // There is no file when the song before had no cover either.
            synchronized(cover) { val _ = target.delete() }
            return
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= ARTWORK_SIZE) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
            ?: return
        synchronized(cover) {
            val whole = target.outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it)
            }
            if (!whole) {
                val _ = target.delete()
            }
        }
        bitmap.recycle()
    }

    fun artworkBitmap(context: Context) = synchronized(cover) {
        artwork(context).takeIf(File::isFile)?.let { BitmapFactory.decodeFile(it.path) }
    }
    private const val ARTWORK_SIZE = 192
}

@androidx.media3.common.util.UnstableApi
class NowPlayingWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views(context)) }
        // A widget that was just put on the home screen has no cover yet.
        onPlaced?.invoke()
    }

    companion object {
        /** Set by the playback service while it runs, to load the cover for a new widget. */
        @Volatile internal var onPlaced: (() -> Unit)? = null

        /** Whether a widget is on the home screen. */
        fun isPlaced(context: Context) = ids(context, AppWidgetManager.getInstance(context))
            .isNotEmpty()

        private fun ids(context: Context, manager: AppWidgetManager) =
            manager.getAppWidgetIds(ComponentName(context, NowPlayingWidget::class.java))

        /** Redraws every widget on the home screen. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            ids(context, manager).forEach { manager.updateAppWidget(it, views(context)) }
        }

        private fun mediaButton(context: Context, code: Int): PendingIntent {
            val button = Intent(Intent.ACTION_MEDIA_BUTTON)
                .setClass(context, PlaybackService::class.java)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            // Android starts the service of an app that does not run only as one of the
            // foreground. The button of play starts it that way. The other buttons need a queue in
            // the player, so they reach a service that runs.
            return if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                PendingIntent.getForegroundService(context, code, button, flags)
            } else {
                PendingIntent.getService(context, code, button, flags)
            }
        }

        fun views(context: Context): RemoteViews {
            val snapshot = WidgetState.read(context)
            // Android can end the app while a song plays, and nothing changes what was written
            // then. So the sign of pause holds only while the player service runs.
            val playing = snapshot?.playing == true && PlaybackService.openSession != null
            return RemoteViews(context.packageName, R.layout.widget_now_playing).apply {
                setTextViewText(
                    R.id.widget_title,
                    snapshot?.title ?: context.getString(R.string.app_name)
                )
                setTextViewText(
                    R.id.widget_artist,
                    snapshot?.artist?.ifBlank { null }
                        ?: if (snapshot == null) {
                            context.getString(R.string.widget_nothing_playing)
                        } else {
                            ""
                        }
                )
                WidgetState.artworkBitmap(context)?.let {
                    setImageViewBitmap(R.id.widget_artwork, it)
                }
                    ?: setImageViewResource(R.id.widget_artwork, R.drawable.ic_launcher_foreground)
                setImageViewResource(
                    R.id.widget_play,
                    if (playing) {
                        R.drawable.ic_widget_pause
                    } else {
                        R.drawable.ic_widget_play
                    }
                )
                setOnClickPendingIntent(
                    R.id.widget_previous,
                    mediaButton(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                )
                setOnClickPendingIntent(
                    R.id.widget_play,
                    mediaButton(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                )
                setOnClickPendingIntent(
                    R.id.widget_next,
                    mediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
                )
                val open = PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                setOnClickPendingIntent(R.id.widget_artwork, open)
                setOnClickPendingIntent(R.id.widget_title, open)
                setOnClickPendingIntent(R.id.widget_artist, open)
            }
        }
    }
}
