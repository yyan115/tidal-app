package io.github.yyan115.opentune.playback

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.Equalizer

/** The session that all sound of the device runs through, where every app meets. */
private const val SHARED_SESSION = 0

/** How many sessions of this app are asked when the shared one refuses. */
private const val OWN_SESSIONS = 3

/**
 * What [read] gives for the shared session, and when that one refuses, for a session of this app,
 * which [own] makes. Another app can hold the equalizer of the shared session, and this one gets no
 * say there then. Android 10 refuses a new session now and then, so more than one is asked.
 */
internal fun <T> onOwnSessionWhenHeld(own: () -> Int, read: (session: Int) -> T): T {
    //noinspection SilentRunCatching: what the last session refuses reaches the caller
    var answer = runCatching { read(SHARED_SESSION) }
    for (attempt in 1..OWN_SESSIONS) {
        if (answer.isSuccess) break
        //noinspection SilentRunCatching: what the last session refuses reaches the caller
        answer = runCatching { read(own()) }
    }
    return answer.getOrThrow()
}

/** The bands, range and presets of the built-in equalizer, or null when the device has none. */
data class EqualizerInfo(
    val minLevel: Int,
    val maxLevel: Int,
    val centerHz: List<Int>,
    val presets: List<Preset>
) {
    data class Preset(val name: String, val levels: List<Int>)
    val bands get() = centerHz.size

    /**
     * What the list of presets offers: [flat] of the app first, and the presets of the phone
     * without the one of the same name that some phones have.
     */
    fun choices(flat: String): List<Pair<String, List<Int>>> = (
        listOf(flat to List(bands) { 0 }) + presets.map { it.name to it.levels }
        ).distinctBy { it.first.lowercase() }

    companion object {
        /** Some devices fill the end of a preset name with NUL characters. */
        internal fun cleanName(raw: String): String =
            raw.trim { it == '\u0000' || it.isWhitespace() }

        /**
         * Reads the equalizer of the device. A device without one, or one that refuses, goes to
         * [failed] and gives null.
         */
        //noinspection SilentRunCatching: the caller writes the failure to the log through failed
        fun read(context: Context, failed: (Throwable) -> Unit): EqualizerInfo? = runCatching {
            val audio = context.getSystemService(AudioManager::class.java)
            onOwnSessionWhenHeld(audio::generateAudioSessionId, ::readOn)
        }.onFailure(failed).getOrNull()

        private fun readOn(session: Int): EqualizerInfo {
            val effect = Equalizer(0, session)
            return try {
                val bands = effect.numberOfBands.toInt()
                val presets = (0 until effect.numberOfPresets).map { index ->
                    effect.usePreset(index.toShort())
                    Preset(
                        cleanName(effect.getPresetName(index.toShort())),
                        (0 until bands).map { effect.getBandLevel(it.toShort()).toInt() }
                    )
                }
                EqualizerInfo(
                    effect.bandLevelRange[0].toInt(),
                    effect.bandLevelRange[1].toInt(),
                    (0 until bands).map { effect.getCenterFreq(it.toShort()) / 1000 },
                    presets
                )
            } finally {
                effect.release()
            }
        }
    }
}
