package io.github.yyan115.opentune.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.kilohertz
import io.github.yyan115.opentune.playback.AndroidMixerPort
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.OutputDevice
import io.github.yyan115.opentune.playback.PlaybackPath

/** The text of the debug log that the listener reads, saves and shares. Its words are fixed English, for whoever looks into a fault. */
@UnstableApi
object DebugReport {
    private const val COLUMN = 16

    const val TITLE = "OpenTune debug log"

    /** A part of the report: its name and its lines. */
    data class Section(val name: String, val lines: List<String>)

    fun sections(app: OpenTuneApp): List<Section> {
        val entries = app.debugLog.entries()
        val settings = app.settings.state.value
        return listOf(
            Section("App", listOf("${BuildConfig.VERSION_NAME}, ${source(app)}")),
            Section("Phone", listOf("${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")),
            Section("Audio settings", listOf(listOf(quality(settings.quality), "bit-perfect ${onOff(settings.bitPerfect)}", "equalizer ${onOff(settings.equalizer)}",
                "normalization ${settings.normalization}").joinToString(", "))),
            Section("Audio devices", devices(app)),
            Section("Playback", DebugLog.format(entries.filter { it.kind == DebugLog.Kind.PLAYBACK })),
            Section("Errors", DebugLog.format(entries.filter { it.kind == DebugLog.Kind.ERROR })),
        ).map { if (it.lines.isEmpty()) it.copy(lines = listOf("none")) else it }
    }

    /** The report as the text file that is saved and shared, with the names in one column. */
    fun text(sections: List<Section>): String = buildString {
        appendLine(TITLE)
        for ((name, lines) in sections) {
            appendLine(name.padEnd(COLUMN) + lines.first())
            lines.drop(1).forEach { appendLine(" ".repeat(COLUMN) + it) }
        }
    }

    fun build(app: OpenTuneApp): String = text(sections(app))

    private fun onOff(value: Boolean) = if (value) "on" else "off"

    private fun quality(value: AudioQuality) = when (value) {
        AudioQuality.LOW -> "Low"; AudioQuality.HIGH -> "High"; AudioQuality.LOSSLESS -> "Lossless"; AudioQuality.HI_RES_LOSSLESS -> "Max"
    }

    /** Which app installed this one. A package of an installer says nothing about the listener. */
    private fun source(context: Context): String {
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            else @Suppress("DEPRECATION") context.packageManager.getInstallerPackageName(context.packageName)
        }.getOrNull()
        return when {
            installer == null || installer.endsWith(".packageinstaller") -> "APK file"
            installer.startsWith("dev.imranr.obtainium") -> "Obtainium"
            else -> "installed by $installer"
        }
    }

    private fun devices(app: OpenTuneApp): List<String> {
        val audio = app.getSystemService(AudioManager::class.java)
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { device ->
            when (PlaybackPath.kind(device.type)) {
                OutputDevice.SPEAKER -> "Phone speaker"
                OutputDevice.WIRED -> "Wired headphones"
                // The name of a paired device can hold the name of its owner.
                OutputDevice.BLUETOOTH -> "Bluetooth device"
                OutputDevice.USB -> listOfNotNull("USB: ${device.productName}", bitPerfectFormats(audio, device.id)).joinToString(", ")
                OutputDevice.OTHER -> null
            }
        }.distinct()
    }

    /** What the USB device takes unchanged, such as "16 and 32 bit, 44.1 to 384 kHz". Android 14 and later tell it. */
    private fun bitPerfectFormats(audio: AudioManager, id: Int): String? {
        if (Build.VERSION.SDK_INT < 34) return null
        val attributes = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
        val formats: List<DacFormat> = AndroidMixerPort(audio) { attributes }.offered(Dac(id, ""))
        if (formats.isEmpty()) return null
        val depths = formats.map { it.bits }.distinct().sorted().joinToString(" and ")
        val rates = formats.map { it.sampleRate }.sorted()
        return "$depths bit, ${kilohertz(rates.first())} to ${kilohertz(rates.last())} kHz"
    }

    /** Writes into the log why Android ended the app since the last start, when it ended by a fault. Android 11 and later keep that. */
    fun recordExits(app: OpenTuneApp) {
        if (Build.VERSION.SDK_INT < 30) return
        val store = app.getSharedPreferences("debug", Context.MODE_PRIVATE)
        val seen = store.getLong("exit", 0)
        val exits = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8).filter { it.timestamp > seen }
        if (exits.isEmpty()) return
        exits.asReversed().forEach { exit ->
            val reason = when (exit.reason) {
                ApplicationExitInfo.REASON_ANR -> "The app stopped responding"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "The app crashed in native code"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "Android closed the app to free memory"
                else -> null
            }
            if (reason != null) app.debugLog.error("$reason on ${java.text.SimpleDateFormat("yyyy-MM-dd 'at' HH:mm", java.util.Locale.ROOT).format(java.util.Date(exit.timestamp))}")
        }
        store.edit().putLong("exit", exits.maxOf { it.timestamp }).apply()
    }
}
