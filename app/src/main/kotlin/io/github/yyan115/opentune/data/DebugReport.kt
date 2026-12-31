package io.github.yyan115.opentune.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.usage.UsageStatsManager
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.kilohertz
import io.github.yyan115.opentune.playback.AndroidMixerPort
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.OutputDevice
import io.github.yyan115.opentune.playback.PlaybackPath
import io.github.yyan115.opentune.ui.AppLinks
import java.util.Locale

/**
 * The text of the debug log that the listener reads, saves and shares. Its words are fixed English,
 * for whoever looks into a fault.
 */
@UnstableApi
object DebugReport {
    const val TITLE = "OpenTune debug log"

    /** What is true now, above the timeline of what happened. */
    fun header(app: OpenTuneApp): List<String> {
        val settings = app.settings.state.value
        val audio = app.getSystemService(AudioManager::class.java)
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
            device(it.type, it.productName) != null
        }
        return listOf(
            "OpenTune ${BuildConfig.VERSION_NAME} · ${source(app)}",
            "${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL} · " +
                "Android ${Build.VERSION.RELEASE} " +
                "(API ${Build.VERSION.SDK_INT}, build ${Build.ID}) · " + "${network(app)}",
            "Quality ${quality(settings.quality)}, mobile ${quality(settings.mobileQuality)} · " +
                "bit-perfect ${onOff(
                    settings.bitPerfect
                )} · equalizer ${onOff(settings.equalizer)} · " +
                "normalization ${settings.normalization}",
            "Power: ${power(app)}",
            "Storage: ${storage(app)} · permissions: ${permissions(app)}",
            "Outputs: ${
                outputs.mapNotNull { device(it.type, it.productName) }.distinct()
                    .ifEmpty { listOf("none") }.joinToString(" · ")
            }"
        ) + outputs.filter {
            PlaybackPath.kind(it.type) == OutputDevice.USB
        }.map { "${device(it.type, it.productName)}: ${formatsOf(audio, it.id)}" }
    }

    /**
     * Battery use, background limits, battery saver and Data Saver: what decides whether downloads
     * and playback may run in the background.
     */
    private fun power(context: Context): String {
        val power = context.getSystemService(PowerManager::class.java)
        val activity = context.getSystemService(ActivityManager::class.java)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val bucket = context.getSystemService(
            UsageStatsManager::class.java
        ).appStandbyBucket.let { bucket ->
            when (bucket) {
                UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
                UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working set"
                UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
                UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
                UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "restricted"
                else -> "bucket $bucket"
            }
        }
        val dataSaver = when (connectivity.restrictBackgroundStatus) {
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "on"
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "on, app allowed"
            else -> "off"
        }
        return listOf(
            "battery use ${if (power.isIgnoringBatteryOptimizations(context.packageName)) {
                "unrestricted"
            } else {
                "optimized"
            }}",
            "background ${if (activity.isBackgroundRestricted) "restricted" else "allowed"}",
            "standby $bucket",
            "battery saver ${onOff(power.isPowerSaveMode)}",
            "Data Saver $dataSaver"
        ).joinToString(" · ")
    }

    private fun storage(context: Context): String = String.format(
        Locale.ROOT,
        "%.1f GB free",
        StatFs(context.filesDir.path).availableBytes / 1e9
    )

    private fun permissions(app: OpenTuneApp): String = listOf(
        "notifications ${if (NotificationManagerCompat.from(app).areNotificationsEnabled()) {
            "allowed"
        } else {
            "blocked"
        }}",
        "app links ${if (!AppLinks.applies()) "asked per link" else onOff(AppLinks.allowed(app))}",
        // The report is asked for when something is wrong, also with the library.
        app.debugLog.readOrNull(Fault.LIBRARY_UNREADABLE, "music folders") {
            "${app.library.folders().size} music folders"
        } ?: "music folders unreadable"
    ).joinToString(", ")

    /**
     * Every format of the USB device [id], as Android lists them for the mixer and for bit-perfect
     * output, and the rates and depths that the device itself reports. The two differ when Android
     * leaves out a format that the device has.
     */
    fun formatsOf(audio: AudioManager, id: Int): String {
        val info = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }
            ?: return "gone"
        val reported =
            "device reports ${info.sampleRates.toList().sorted().ifEmpty {
                null
            }?.joinToString(" ") { kilohertz(it) }?.let { "$it kHz" } ?: "any rate"}, " +
                (
                    info.encodings.toList().mapNotNull(::depthOf).distinct().sorted().ifEmpty {
                        null
                    }?.joinToString("/") { "$it-bit" }
                        ?: "any depth"
                    ) + ", " + (
                    info.channelCounts.toList().distinct().sorted().ifEmpty {
                        null
                    }?.joinToString("/") { "$it ch" }
                        ?: "any channels"
                    )
        if (Build.VERSION.SDK_INT < 34) return reported
        val attributes = android.media.AudioAttributes.Builder().setUsage(
            android.media.AudioAttributes.USAGE_MEDIA
        ).build()
        val listed = AndroidMixerPort(audio) {
            attributes
        }.listed(Dac(id, info.productName.toString()))
        fun group(bitPerfect: Boolean) = listed.filter { it.bitPerfect == bitPerfect }.groupBy {
            it.depth to
                it.channels
        }.entries
            .joinToString(" | ") { (kind, formats) ->
                "${kind.first} ${kind.second} ch at ${formats.map {
                    it.sampleRate
                }.distinct().sorted().joinToString(", ") { kilohertz(it) }} kHz"
            }
            .ifEmpty { "none" }
        return "bit-perfect: ${group(true)} · mixer: ${group(false)} · $reported"
    }

    private fun depthOf(encoding: Int): Int? = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 8
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    /** The header and the timeline, with an empty line between them, as the page shows them. */
    fun lines(header: List<String>, entries: List<DebugLog.Entry>, names: Boolean): List<String> =
        header + "" + DebugLog.format(entries, names)

    /** The report as the text file that is saved and shared. */
    fun text(lines: List<String>): String =
        (listOf(TITLE) + lines).joinToString("\n", postfix = "\n")

    fun onOff(value: Boolean) = if (value) "on" else "off"

    fun quality(value: AudioQuality) = when (value) {
        AudioQuality.LOW -> "Low"
        AudioQuality.HIGH -> "High"
        AudioQuality.LOSSLESS -> "Lossless"
        AudioQuality.HI_RES_LOSSLESS -> "Max"
    }

    /** The kind of the network that the app uses now. Its name and its addresses are never read. */
    fun network(context: Context): String {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = try {
            connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        } catch (error: SecurityException) {
            //noinspection SilentCatch: the text names the failure in place of the network, and goes into the log and the report
            return "network unreadable: ${error.javaClass.simpleName}"
        }
        return network(capabilities)
    }

    fun network(capabilities: NetworkCapabilities?): String {
        if (capabilities == null) return "no network"
        val kind = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other network"
        }
        return listOfNotNull(
            kind,
            "VPN".takeIf { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
            "metered".takeUnless {
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            },
            "no internet".takeUnless {
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
        ).joinToString(", ")
    }

    /** Which app installed this one. A package of an installer says nothing about the listener. */
    private fun source(context: Context): String {
        val installer = try {
            if (Build.VERSION.SDK_INT >= 30) {
                context.packageManager.getInstallSourceInfo(
                    context.packageName
                ).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        } catch (error: Exception) {
            //noinspection SilentCatch: the header of the report names the failure in place of the source
            return "source unreadable: ${error.javaClass.simpleName}"
        }
        return when {
            installer == null || installer.endsWith(".packageinstaller") -> "APK file"
            installer.startsWith("dev.imranr.obtainium") -> "Obtainium"
            else -> "installed by $installer"
        }
    }

    /**
     * An output as the log names it, or null for one that music never plays on. A USB device has
     * the name that its maker gave it. A Bluetooth device has a name that its owner can change,
     * often to their own, so it is never named.
     */
    fun device(type: Int, name: CharSequence?): String? = when (PlaybackPath.kind(type)) {
        OutputDevice.SPEAKER -> "phone speaker"
        OutputDevice.WIRED -> "wired headphones"
        OutputDevice.BLUETOOTH -> "Bluetooth device"
        OutputDevice.USB -> "USB $name"
        OutputDevice.OTHER -> null
    }

    /**
     * Writes into the log why Android ended the app since the last start, with the words of
     * Android. Android 11 and later keep that. For a frozen app or a crash in native code, Android
     * also keeps what each thread was doing, and the log holds the part of the main thread.
     */
    fun recordExits(app: OpenTuneApp) {
        if (Build.VERSION.SDK_INT < 30) return
        val store = app.getSharedPreferences("debug", Context.MODE_PRIVATE)
        val history = app.getSystemService(
            ActivityManager::class.java
        ).getHistoricalProcessExitReasons(null, 0, 8)
        // The stops that were written are known by their times and not by the latest one of them,
        // which would hide every later stop after the clock of the phone had been ahead. The one
        // time of an earlier version counts while it does not lie ahead of the clock.
        val latest = store.getLong("exit", 0).takeIf { it <= System.currentTimeMillis() } ?: 0
        val written = store.getStringSet("exits", null)
        val exits = history.filter {
            if (written == null) it.timestamp > latest else "${it.timestamp}" !in written
        }
        if (exits.isEmpty()) return
        exits.asReversed().forEach { exit ->
            val earlier = EarlierExit(
                exit.reason,
                exit.timestamp,
                exit.description,
                exit.status,
                exit.importance
            ) { traceOf(exit) }
            val (fault, details) = exitLine(earlier)
            if (fault != null) {
                app.debugLog.fault(fault, details)
            } else {
                app.debugLog.add(DebugLog.Category.APP, "previous run ended: $details")
            }
        }
        store.edit().putStringSet("exits", history.map { "${it.timestamp}" }.toSet()).remove("exit")
            .apply()
    }

    /**
     * What Android tells of an earlier run of the app. [trace] reads the trace that Android keeps
     * for a frozen app or a native crash.
     */
    class EarlierExit(
        val reason: Int,
        val timestamp: Long,
        val description: String?,
        val status: Int,
        val importance: Int,
        val trace: () -> String?
    )

    /**
     * The fault of an earlier run, or null for a run that ended without one, and what the line says
     * of it: the reason where it is no fault, the time, the words of Android, the signal of a
     * native crash, the importance and the main thread of the trace.
     */
    fun exitLine(
        exit: EarlierExit,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault()
    ): Pair<Fault?, String> {
        val fault = when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> Fault.NOT_RESPONDING
            ApplicationExitInfo.REASON_CRASH_NATIVE -> Fault.CRASH_NATIVE
            ApplicationExitInfo.REASON_LOW_MEMORY -> Fault.KILLED_FOR_MEMORY
            else -> null
        }
        val moment = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply {
            timeZone = zone
        }.format(java.util.Date(exit.timestamp))
        val traced = exit.reason == ApplicationExitInfo.REASON_ANR ||
            exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
        val details = listOfNotNull(
            exitReason(exit.reason).takeIf { fault == null },
            "on $moment",
            exit.description?.takeIf { it.isNotBlank() }?.let { "\"$it\"" },
            "status ${exit.status}".takeIf {
                exit.reason == ApplicationExitInfo.REASON_SIGNALED ||
                    exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
            },
            "importance ${exit.importance}",
            if (traced) mainThread(exit.trace()) else null
        ).joinToString(", ")
        return fault to details
    }

    /**
     * The trace of [exit], which Android 11 keeps for no exit and Android 12 and later keep for a
     * frozen app and a native crash.
     */
    private fun traceOf(exit: ApplicationExitInfo): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        return try {
            exit.traceInputStream?.bufferedReader()?.use { it.readText() } ?: NO_TRACE
        } catch (error: java.io.IOException) {
            //noinspection SilentCatch: the fault line of the earlier run names the failure in place of the trace
            "$UNREADABLE${error.javaClass.simpleName}"
        }
    }

    /** The lines of the main thread in [trace], or what stands in their place. */
    private fun mainThread(trace: String?): String? {
        if (trace == null) return null
        if (trace == NO_TRACE) return "no trace"
        if (trace.startsWith(UNREADABLE)) {
            return "trace unreadable: ${trace.removePrefix(UNREADABLE)}"
        }
        val lines = trace.lines()
        val start = lines.indexOfFirst { it.startsWith("\"main\"") }
        if (start < 0) return "trace without a main thread"
        return "main thread: " + lines.drop(start).takeWhile {
            it.isNotBlank()
        }.take(MAIN_THREAD_LINES).joinToString(" | ") { it.trim() }
    }

    private const val NO_TRACE = "\u0000no trace"
    private const val UNREADABLE = "\u0000unreadable "

    private const val MAIN_THREAD_LINES = 25

    private fun exitReason(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"

        ApplicationExitInfo.REASON_SIGNALED -> "stopped by Android"

        ApplicationExitInfo.REASON_CRASH -> "crashed"

        ApplicationExitInfo.REASON_USER_REQUESTED ->
            "stopped by the user or removed from recent apps"

        ApplicationExitInfo.REASON_USER_STOPPED -> "user profile stopped"

        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too many resources"

        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"

        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"

        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "a service it used ended"

        ApplicationExitInfo.REASON_OTHER -> "other reason"

        ApplicationExitInfo.REASON_FREEZER -> "frozen and stopped by Android"

        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "app state changed"

        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"

        else -> "reason $reason"
    }
}
