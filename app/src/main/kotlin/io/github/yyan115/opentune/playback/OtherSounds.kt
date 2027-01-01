package io.github.yyan115.opentune.playback

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration

/**
 * The sounds of the usage media that Android says are playing. One that played beside the music
 * while it was heard, such as of a game or of a rain noise, goes with the music. Only a sound that
 * came later takes its place.
 */
class OtherSounds(private val audio: AudioManager) {
    private var beside = emptyList<AudioPlaybackConfiguration>()

    private fun media() = audio.activePlaybackConfigurations
        .filter { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }

    /** Keeps what plays now. It is called while the music is heard, its own sound included. */
    fun heard() {
        beside = media()
    }

    /** Whether a sound plays that was not there when the music was last heard. */
    fun came(): Boolean {
        val now = media()
        return now.size > beside.size || now.any { it !in beside }
    }
}
