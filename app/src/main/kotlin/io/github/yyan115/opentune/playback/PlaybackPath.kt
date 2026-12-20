package io.github.yyan115.opentune.playback

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import io.github.yyan115.opentune.core.DacFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** The kind of device that the audio goes to. */
enum class OutputDevice { SPEAKER, WIRED, BLUETOOTH, USB, OTHER }

/**
 * What happens to the audio of the song that plays, step by step, for the audio details and the
 * debug log. A value that is not known is null.
 *
 * [sourceBits] is the depth of the file or stream, [decoderBits] what the decoder returns and
 * [outputBits] what the app hands to Android. [bitPerfect] says that Android sends the audio to the
 * device unchanged. [formats] are what a USB device takes unchanged.
 */
data class PlaybackPath(
    val sourceBits: Int? = null,
    val decoderBits: Int? = null,
    val outputBits: Int? = null,
    val outputRate: Int? = null,
    val bitPerfect: Boolean = false,
    val device: OutputDevice? = null,
    val deviceName: String = "",
    val formats: List<DacFormat> = emptyList()
) {
    companion object {
        /**
         * The path of the audio that plays, or null while nothing was opened. The service writes it
         * and the screens read it.
         */
        val state = MutableStateFlow<PlaybackPath?>(null)

        fun change(edit: (PlaybackPath) -> PlaybackPath) = state.update {
            edit(it ?: PlaybackPath())
        }

        /**
         * The device that media plays on, as far as this version of Android tells. A question that
         * Android refuses goes to [failed].
         */
        //noinspection SilentRunCatching: the caller writes the failure to the log through failed
        fun device(
            audio: AudioManager,
            attributes: android.media.AudioAttributes,
            failed: (Throwable) -> Unit
        ): AudioDeviceInfo? = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                audio.getAudioDevicesForAttributes(attributes).firstOrNull()
            }
            // Before Android 13 the app is not told. Android prefers a device that was plugged in
            // or connected over the speaker.
            else {
                audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).minByOrNull {
                    rank(kind(it.type))
                }
            }
        }.onFailure(failed).getOrNull()

        fun kind(type: Int): OutputDevice = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE ->
                OutputDevice.SPEAKER

            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET ->
                OutputDevice.WIRED

            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID -> OutputDevice.BLUETOOTH

            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> OutputDevice.USB

            else -> OutputDevice.OTHER
        }

        private fun rank(kind: OutputDevice) = when (kind) {
            OutputDevice.USB -> 0
            OutputDevice.WIRED -> 1
            OutputDevice.BLUETOOTH -> 2
            OutputDevice.SPEAKER -> 3
            OutputDevice.OTHER -> 4
        }
    }
}
