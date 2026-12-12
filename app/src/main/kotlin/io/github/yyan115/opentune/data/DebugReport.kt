package io.github.yyan115.opentune.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
    const val TITLE = "OpenTune debug log"

    /** What is true now, above the timeline of what happened. */
    fun header(app: OpenTuneApp): List<String> {
        val settings = app.settings.state.value
        return listOf(
            "OpenTune ${BuildConfig.VERSION_NAME} · ${source(app)}",
            "${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${network(app)}",
            "Quality ${quality(settings.quality)}, mobile ${quality(settings.mobileQuality)} · bit-perfect ${onOff(settings.bitPerfect)} · equalizer ${onOff(settings.equalizer)} · normalization ${settings.normalization}",
            "Outputs: ${devices(app).joinToString(" · ")}",
        )
    }

    /** The header and the timeline, with an empty line between them, as the page shows them. */
    fun lines(header: List<String>, entries: List<DebugLog.Entry>, names: Boolean): List<String> =
        header + "" + DebugLog.format(entries, names)

    /** The report as the text file that is saved and shared. */
    fun text(lines: List<String>): String = (listOf(TITLE) + lines).joinToString("\n", postfix = "\n")

    fun onOff(value: Boolean) = if (value) "on" else "off"

    fun quality(value: AudioQuality) = when (value) {
        AudioQuality.LOW -> "Low"; AudioQuality.HIGH -> "High"; AudioQuality.LOSSLESS -> "Lossless"; AudioQuality.HI_RES_LOSSLESS -> "Max"
    }

    /** The kind of the network that the app uses now. Its name and its addresses are never read. */
    fun network(context: Context): String {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        return network(runCatching { connectivity.getNetworkCapabilities(connectivity.activeNetwork) }.getOrNull())
    }

    fun network(capabilities: NetworkCapabilities?): String {
        if (capabilities == null) return "no network"
        val kind = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other network"
        }
        return listOfNotNull(kind,
            "VPN".takeIf { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
            "metered".takeUnless { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) },
            "no internet".takeUnless { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }).joinToString(", ")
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

    /**
     * An output as the log names it, or null for one that music never plays on. A USB device has the name that its maker gave it. A Bluetooth
     * device has a name that its owner can change, often to their own, so it is never named.
     */
    fun device(type: Int, name: CharSequence?): String? = when (PlaybackPath.kind(type)) {
        OutputDevice.SPEAKER -> "phone speaker"
        OutputDevice.WIRED -> "wired headphones"
        OutputDevice.BLUETOOTH -> "Bluetooth device"
        OutputDevice.USB -> "USB $name"
        OutputDevice.OTHER -> null
    }

    private fun devices(app: OpenTuneApp): List<String> {
        val audio = app.getSystemService(AudioManager::class.java)
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { output ->
            val named = device(output.type, output.productName) ?: return@mapNotNull null
            if (PlaybackPath.kind(output.type) == OutputDevice.USB) listOfNotNull(named, bitPerfectFormats(audio, output.id)).joinToString(", ") else named
        }.distinct().ifEmpty { listOf("none") }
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

    /** Writes into the log why Android ended the app since the last start. Android 11 and later keep that. */
    fun recordExits(app: OpenTuneApp) {
        if (Build.VERSION.SDK_INT < 30) return
        val store = app.getSharedPreferences("debug", Context.MODE_PRIVATE)
        val seen = store.getLong("exit", 0)
        val exits = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8).filter { it.timestamp > seen }
        if (exits.isEmpty()) return
        exits.asReversed().forEach { exit ->
            val moment = java.text.SimpleDateFormat("yyyy-MM-dd 'at' HH:mm", java.util.Locale.ROOT).format(java.util.Date(exit.timestamp))
            val fault = when (exit.reason) {
                ApplicationExitInfo.REASON_ANR -> "The app stopped responding"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "The app crashed in native code"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "Android closed the app to free memory"
                else -> null
            }
            if (fault != null) app.debugLog.error("$fault on $moment")
            else app.debugLog.add(DebugLog.Category.APP, "the app ended on $moment: ${exitReason(exit.reason)}")
        }
        store.edit().putLong("exit", exits.maxOf { it.timestamp }).apply()
    }

    private fun exitReason(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "it closed itself"
        ApplicationExitInfo.REASON_SIGNALED -> "Android stopped it"
        ApplicationExitInfo.REASON_CRASH -> "it crashed"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "it was stopped from Android or removed from the recent apps"
        ApplicationExitInfo.REASON_USER_STOPPED -> "its user was stopped"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "it used too much of the phone"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission changed"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "it could not start"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "a service that it uses ended"
        ApplicationExitInfo.REASON_FREEZER -> "Android froze it and then stopped it"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "Android changed the app"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "it was updated"
        else -> "reason $reason"
    }
}
