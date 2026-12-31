package io.github.yyan115.opentune

import android.app.Notification
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.NowPlayingWidget
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.pausesAtThePress
import java.io.File
import org.robolectric.Shadows.shadowOf

/**
 * The songs, the widget, the car and the phone around the service of a [ServiceStage], for the
 * random orders of [PlayerAppRunsTest].
 */
@UnstableApi
class PlayerAppWorld(private val stage: ServiceStage) {
    private val app get() = stage.app
    private var car: Player? = null
    private var widget = 0

    /** TIDAL, whose songs come over the network, once [songs] were asked for. */
    lateinit var tidal: StreamingTidal
        private set

    /** Songs of the phone, streams of TIDAL, one of them refused, and one that no decoder reads. */
    val songs: List<Track> by lazy {
        val near = stage.songs(6)
        tidal = StreamingTidal(File(Uri.parse(near[0].localUri).path.orEmpty()).readBytes())
        tidal.connect(app)
        tidal.protectedSongs = setOf(REFUSED)
        val damaged = File(app.filesDir, "damaged.wav")
        damaged.writeBytes(ByteArray(4_096) { (it * 31).toByte() })
        near + StreamingTidal.songs(3) +
            Track(BROKEN, "Broken", "Artist", localUri = Uri.fromFile(damaged).toString())
    }

    fun song(id: String) = songs.first { it.id == id }

    fun placeWidget() {
        val manager = AppWidgetManager.getInstance(app)
        widget = shadowOf(manager)
            .createWidget(NowPlayingWidget::class.java, R.layout.widget_now_playing)
    }

    private fun shownWidget(): View = shadowOf(AppWidgetManager.getInstance(app)).getViewFor(widget)

    fun widgetTitle() = shownWidget().findViewById<TextView>(R.id.widget_title).text.toString()

    /** Whether the button in the middle of the widget shows pause. */
    fun widgetPauses(): Boolean {
        val drawn = shownWidget().findViewById<ImageView>(R.id.widget_play).drawable
        return shadowOf(drawn).createdFromResId == R.drawable.ic_widget_pause
    }

    /** Taps a button of the widget, and gives the service what the tap sends. */
    fun tapWidget(button: Int) {
        var sent = shadowOf(app).nextStartedService
        while (sent != null) sent = shadowOf(app).nextStartedService
        val _ = shownWidget().findViewById<View>(button).performClick()
        stage.start(checkNotNull(shadowOf(app).nextStartedService) { "The tap sent nothing" })
    }

    /** Presses the button of a headset. */
    fun pressHeadset() = stage.start(
        Intent(Intent.ACTION_MEDIA_BUTTON).setClass(app, PlaybackService::class.java).putExtra(
            Intent.EXTRA_KEY_EVENT,
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK)
        )
    )

    /** The player as a car has it. */
    fun car(): Player = car ?: stage.controller().also { car = it }

    /** The service and the screen end and start again, and the car connects anew. */
    fun restart() {
        car = null
        stage.restart()
    }

    private val audio get() = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Tells the player of a change of the audio focus, as Android does. */
    fun focus(change: Int) {
        val request = checkNotNull(shadowOf(audio).lastAudioFocusRequest) { "No focus was asked" }
        request.listener.onAudioFocusChange(change)
    }

    fun unplug() = app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))

    /** Whether the widget and the screen show what the player does, or what does not fit. */
    fun shownWrong(): String? {
        val player = stage.player
        val screen = stage.model.state.value.playback
        val ids = stage.queue
        val title = player.currentMediaItem?.mediaMetadata?.title?.toString()
        val pauses = ids.isNotEmpty() && player.pausesAtThePress
        val current = ids.isEmpty() || screen.index == player.currentMediaItemIndex
        return when {
            !screen.known -> "the screen does not know the queue"

            screen.queue.map(Track::id) != ids -> "the screen lists ${screen.queue.map(Track::id)}"

            !current -> "the screen shows place ${screen.index}"

            screen.playing != player.isPlaying -> "the screen says playing ${screen.playing}"

            ids.isNotEmpty() && screen.pauses != pauses -> "the screen shows pause ${screen.pauses}"

            screen.shuffle != player.shuffleModeEnabled ->
                "the screen says shuffle ${screen.shuffle}"

            screen.repeat != player.repeatMode -> "the screen says repeat ${screen.repeat}"

            widgetTitle() != (title ?: app.getString(R.string.app_name)) ->
                "the widget names ${widgetTitle()}, not $title"

            widgetPauses() != pauses -> "the widget shows pause ${widgetPauses()}"

            else -> null
        }
    }

    /** Whether the media notification shows what the player does, or what does not fit. */
    fun notifiedWrong(): String? {
        val player = stage.player
        if (player.playbackState != Player.STATE_READY) return null
        val manager = app.getSystemService(NotificationManager::class.java)
        val note = shadowOf(manager).allNotifications.lastOrNull { it.actions != null }
            ?: return null
        val title = player.currentMediaItem?.mediaMetadata?.title?.toString()
        val shown = note.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val button = note.actions.map { it.title.toString() }
        val expected = if (player.pausesAtThePress) "Pause" else "Play"
        return when {
            shown != title -> "the notification names $shown, not $title"
            expected !in button -> "the notification offers $button, not $expected"
            else -> null
        }
    }

    fun close() {
        tidal.gone = false
        app.replaceTidal(null)
    }

    companion object {
        const val BROKEN = "local:broken"

        /** The stream that TIDAL offers with a content protection only. */
        val REFUSED = StreamingTidal.songs(3).last().id
        val UNPLAYABLE = setOf(BROKEN, REFUSED)
    }
}
