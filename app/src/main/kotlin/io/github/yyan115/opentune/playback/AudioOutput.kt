// The file keeps its name, although it does not match the name of the class.
@file:Suppress("ktlint:standard:filename")

package io.github.yyan115.opentune.playback

import android.media.audiofx.Equalizer

/** The bands, range and presets of the built-in equalizer, or null when the device has none. */
data class EqualizerInfo(
    val minLevel: Int,
    val maxLevel: Int,
    val centerHz: List<Int>,
    val presets: List<Preset>
) {
    data class Preset(val name: String, val levels: List<Int>)
    val bands get() = centerHz.size

    companion object {
        /** Some devices fill the end of a preset name with NUL characters. */
        internal fun cleanName(raw: String): String =
            raw.trim { it == '\u0000' || it.isWhitespace() }

        /** Reads the equalizer of the device. A device without one, or one that refuses, goes to [failed] and gives null. */
        //noinspection SilentRunCatching: the caller writes the failure to the log through failed
        fun read(failed: (Throwable) -> Unit): EqualizerInfo? = runCatching {
            val effect = Equalizer(0, 0)
            try {
                val bands = effect.numberOfBands.toInt()
                val presets = (0 until effect.numberOfPresets).map { index ->
                    effect.usePreset(index.toShort())
                    Preset(
                        cleanName(effect.getPresetName(index.toShort())),
                        (0 until bands).map {
                            effect.getBandLevel(it.toShort()).toInt()
                        }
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
        }.onFailure(failed).getOrNull()
    }
}
