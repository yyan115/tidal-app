package io.github.yyan115.opentune.playback

import android.media.AudioTrack
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.DebugReport

/**
 * Reads of the track of Android under an output of the player. The player releases a track when a
 * song changes, on its own thread, and Android then refuses every read of that track. A read can
 * come just after that, so each read here gives a released track as such.
 */
@UnstableApi
object OutputReads {
    /**
     * The frames that [track] has played, as Android counts them in 32 bits, or null for a track
     * that was released.
     */
    fun playedFrames(track: AudioTrack): Long? = try {
        track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
    } catch (released: IllegalStateException) {
        //noinspection SilentCatch: a released track has no position, and the next read is of the track of the next song
        null
    }

    /**
     * The device that [track] plays to, as the log names it, or null when it has none or was
     * released.
     */
    fun device(track: AudioTrack): String? = try {
        track.routedDevice?.let { DebugReport.device(it.type, it.productName) }
    } catch (released: IllegalStateException) {
        //noinspection SilentCatch: a released track plays to no device, which the caller writes as such
        null
    }

    /**
     * The underruns, the device and the state of [track] for a line of the log, or "track
     * released".
     */
    fun report(track: AudioTrack): String = try {
        val state = when (track.playState) {
            AudioTrack.PLAYSTATE_PLAYING -> "playing"
            AudioTrack.PLAYSTATE_PAUSED -> "paused"
            else -> "stopped"
        }
        listOf(
            "${track.underrunCount} underruns",
            "routed to ${device(track) ?: "no device"}",
            "track $state"
        ).joinToString(", ")
    } catch (released: IllegalStateException) {
        //noinspection SilentCatch: the line of the log says that the track was released
        "track released"
    }
}
