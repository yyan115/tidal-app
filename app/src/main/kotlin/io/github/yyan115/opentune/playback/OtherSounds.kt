package io.github.yyan115.opentune.playback

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.SystemClock

/**
 * The sounds of the usage media that Android says are playing. One that played beside the music
 * while it was heard, such as of a game or of a rain noise, goes with the music. Only a sound that
 * came later takes its place. Speech that came later does so only when it goes on, as a short
 * prompt of a navigation voice or of text to speech ends by itself.
 */
class OtherSounds(private val audio: AudioManager) {
    private var beside = emptyList<AudioPlaybackConfiguration>()

    /** When the speech that came was first seen, or null while none plays. */
    private var spokenSince: Long? = null

    private fun media() = audio.activePlaybackConfigurations
        .filter { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }

    private fun List<AudioPlaybackConfiguration>.ofSpeech(speech: Boolean) =
        filter { (it.audioAttributes.contentType == SPEECH) == speech }

    /** Whether a sound plays now, of speech or not, that did not play beside the music. */
    private fun newer(speech: Boolean): Boolean {
        val now = media().ofSpeech(speech)
        val before = beside.ofSpeech(speech)
        return now.size > before.size || now.any { it !in before }
    }

    /** Keeps what plays now. It is called while the music is heard, its own sound included. */
    fun heard() {
        beside = media()
        spokenSince = null
    }

    /** Whether a sound has come that takes the place of the music. */
    fun came(): Boolean {
        val now = SystemClock.elapsedRealtime()
        spokenSince = if (newer(speech = true)) spokenSince ?: now else null
        val talksOn = spokenSince?.let { now - it >= SHORT_SPEECH_MS } == true
        return newer(speech = false) || talksOn
    }

    /** Whether speech plays that can still be a short prompt. */
    fun speaks(): Boolean = !came() && spokenSince != null

    companion object {
        private const val SPEECH = AudioAttributes.CONTENT_TYPE_SPEECH

        /** The longest speech that still counts as a prompt which the music waits for. */
        const val SHORT_SPEECH_MS = 30_000L
    }
}
