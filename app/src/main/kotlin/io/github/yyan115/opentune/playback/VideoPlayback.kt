package io.github.yyan115.opentune.playback

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.OutputStop
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.core.formatLabel
import io.github.yyan115.opentune.core.label
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.Fault

/**
 * Plays a music video. Its sound goes to Android through the outputs that the songs use, so the
 * setting for bit-perfect output holds for it as well: on a USB DAC the sound arrives as the
 * decoder returns it, or the video stops and the app shows the notice that a song gets. A
 * connection that fails is tried once more, as for a song.
 *
 * [video] names the video in the debug log, and [failed] hears that it does not play. The object
 * is used on the main thread and needs [release].
 */
@UnstableApi
class VideoPlayback(
    private val app: OpenTuneApp,
    private val video: DebugLog.Song,
    private val failed: () -> Unit
) {
    /** Why a connection carries no sound: what the screen shows and the line of the log. */
    private class Stop(val shown: OutputStop, val fault: Fault, val detail: String)

    private val audio = app.getSystemService(AudioManager::class.java)
    private val attributes = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val androidBitPerfect = if (Build.VERSION.SDK_INT >= 34) {
        controlOf(AndroidMixerPort(audio) { attributes })
    } else {
        null
    }
    private val bitPerfect: BitPerfectControl? get() = if (Build.VERSION.SDK_INT >= 34) {
        app.mixerPort?.let(::controlOf) ?: androidBitPerfect
    } else {
        null
    }

    // Written on the thread of the player, which reports a failure to the main thread afterwards.
    @Volatile private var stop: Stop? = null

    /** The output that opened last. */
    @Volatile private var output: OpenedOutput? = null
    private var triedAgain = false
    private val main = Handler(Looper.getMainLooper())

    private fun controlOf(port: MixerPort) = BitPerfectControl(
        port,
        { app.debugLog.add(Category.AUDIO, it, video) },
        app.reportedDacs
    ) { app.settings.state.value.bitPerfect }

    private val events = object : BitPerfectOutputProvider.Events {
        override fun bitPerfectFailed(
            dac: Dac,
            format: DacFormat,
            reason: String,
            cause: Throwable?
        ) {
            stop = failedOn(format.label(), "${dac.name}, $reason")
            app.debugLog.fault(
                Fault.BIT_PERFECT_REFUSED,
                "${format.label()} on ${dac.name}: $reason",
                cause,
                video
            )
        }

        override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
            val label = formatLabel(songBits, sampleRate)
            stop = Stop(
                OutputStop.BitPerfectUnavailable(label),
                Fault.BIT_PERFECT_UNAVAILABLE,
                "no $label format on ${dac.name}"
            )
        }

        override fun playsThroughMixer(dac: Dac, output: OpenedOutput) {
            main.post { this@VideoPlayback.playsThroughMixer(dac, output) }
        }
    }

    private fun waitsForASong() = app.songPlays && bitPerfect?.on() == true

    private val outputs = PlatformOutputs(
        { bitPerfect },
        {
            stop = null
            output = it
        },
        events,
        { app.audioOutputs(it) },
        // A move of the position opens an output also for a paused video, which would take the
        // connection of a song that plays.
        waits = ::waitsForASong,
        routed = { app.routedDac(it) }
    )

    val player: ExoPlayer = buildVideoPlayer(
        app,
        OpenTuneRenderers(
            app,
            outputs::build,
            refuse = outputs::refusal,
            stands = outputs::stands
        )
    )

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            app.videoPlays = player.playWhenReady &&
                player.playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)
        }

        override fun onPlayerError(error: PlaybackException) {
            val reason = reducedBy(error) ?: stop ?: brokenBy(error)
            stop = null
            if (reason == null) failed() else stopFor(reason, error.errorCodeName)
        }
    }

    /**
     * The video stops for [reason]. A connection that failed is tried once more before that.
     * [cause] names the failure in the log.
     */
    private fun stopFor(reason: Stop, cause: String) {
        if (reason.shown is OutputStop.BitPerfect && !triedAgain) {
            triedAgain = true
            app.debugLog.add(Category.AUDIO, "bit-perfect output reopens once: $cause", video)
            player.reopenOutput()
            return
        }
        app.debugLog.fault(reason.fault, reason.detail, song = video)
        bitPerfect?.release()
        player.pause()
        app.outputStopped.value = reason.shown
        failed()
    }

    /**
     * Android sends the sound of [output] to [dac] through its mixer. The output opens again and
     * asks for a connection, and when none can be asked for, that counts as a connection that
     * failed, as for a song.
     */
    private fun playsThroughMixer(dac: Dac, output: OpenedOutput) {
        if (output !== this.output || !player.playWhenReady) return
        val label = formatLabel(
            BitPerfectOutputProvider.bitsOf(output.encoding) ?: 16,
            output.sampleRate
        )
        app.debugLog.add(
            Category.AUDIO,
            "bit-perfect output missing: ${dac.name} gets $label through the mixer",
            video
        )
        if (output.bitPerfect == null && bitPerfect?.wanted() == true) {
            player.reopenOutput()
        } else {
            stopFor(
                failedOn(label, "${dac.name}, sent through the mixer"),
                "sent through the mixer"
            )
        }
    }

    /**
     * A connection is set up when an output opens, so a USB device that comes or goes needs a new
     * output. A paused video gets one when it plays again.
     */
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed(added)
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed(removed)

        private fun changed(devices: Array<out AudioDeviceInfo>) {
            val usb = devices.any {
                it.isSink && PlaybackPath.kind(it.type) == OutputDevice.USB
            }
            if (usb && bitPerfect?.on() == true && player.playWhenReady &&
                player.playerError == null
            ) {
                player.reopenOutput()
            }
        }
    }

    private val watch = VideoStallWatch(player, main, ::stoodStill)

    init {
        player.addListener(listener)
        audio.registerAudioDeviceCallback(devices, main)
    }

    /** An output that stands still gets a new one once, as for a song. */
    private fun stoodStill(again: Boolean) {
        if (!again) {
            app.debugLog.fault(Fault.OUTPUT_STALLED, "reopening", song = video)
            player.reopenOutput()
            return
        }
        triedAgain = true
        val format = output?.bitPerfect
        stopFor(
            if (format != null) {
                failedOn(format.label(), "the output stood still again")
            } else {
                Stop(OutputStop.Unresponsive, Fault.OUTPUT_STALLED_AGAIN, "the video")
            },
            "stood still"
        )
    }

    private fun failedOn(label: String, detail: String) = Stop(
        OutputStop.BitPerfect(label),
        Fault.BIT_PERFECT_FAILED,
        "$label on $detail"
    )

    /** The sound would arrive with fewer bits than the video holds. */
    private fun reducedBy(error: PlaybackException): Stop? =
        error.causes.filterIsInstance<BitPerfectReducedException>().firstOrNull()?.let {
            Stop(
                OutputStop.BitPerfectReduced(it.label),
                Fault.BIT_PERFECT_REDUCED,
                "this phone returns ${it.label} with ${it.bits} bits, ${it.dac.name} plays"
            )
        }

    /** A connection that opened and then failed to take the sound. */
    private fun brokenBy(error: PlaybackException): Stop? {
        val format = output?.bitPerfect ?: return null
        if (error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED &&
            error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
        ) {
            return null
        }
        return failedOn(format.label(), "${bitPerfect?.playing()?.name}, ${error.errorCodeName}")
    }

    fun release() {
        watch.end()
        audio.unregisterAudioDeviceCallback(devices)
        player.removeListener(listener)
        output = null
        player.release()
        app.videoPlays = false
    }
}
