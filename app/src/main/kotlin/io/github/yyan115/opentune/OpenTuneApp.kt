package io.github.yyan115.opentune

import android.app.Application
import android.net.ConnectivityManager
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import io.github.yyan115.opentune.core.AppHttp
import io.github.yyan115.opentune.core.Placeholders
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.data.AppSettings
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.LocalImporter
import io.github.yyan115.opentune.data.OfflineExporter
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.coverFiles
import io.github.yyan115.opentune.data.coverLoader
import io.github.yyan115.opentune.data.libraryGuard
import io.github.yyan115.opentune.data.pruneOldSongLists
import io.github.yyan115.opentune.playback.AudioSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The app. The unit tests build on it, so it is open. */
@androidx.media3.common.util.UnstableApi
open class OpenTuneApp :
    Application(),
    SingletonImageLoader.Factory {
    /** When the app started. A file that was written before is from an earlier start. */
    val startedAt = System.currentTimeMillis()
    val sessions by lazy { SecureSessionStore(this) }
    val settings by lazy {
        AppSettings(this) { lines -> lines.forEach { debugLog.add(DebugLog.Category.SET, it) } }
    }
    val debugLog by lazy { DebugLog(java.io.File(filesDir, "debug/events.log")) }

    /** Set when the audio output stopped for good, until the screen has said so. */
    val outputStopped = kotlinx.coroutines.flow.MutableStateFlow<OutputStop?>(null)

    /**
     * Wraps every audio output of Android that a player opens. It is the last place that the
     * samples pass in the app. Tests put an output that stops or one that records in its place.
     */
    @androidx.annotation.VisibleForTesting
    @Volatile var audioOutputs: (
        androidx.media3.exoplayer.audio.AudioOutput
    ) -> androidx.media3.exoplayer.audio.AudioOutput = { it }

    /**
     * What Android offers for bit-perfect output. Tests put a USB DAC of their own in its place.
     * Null asks Android.
     */
    @androidx.annotation.VisibleForTesting
    @Volatile var mixerPort: io.github.yyan115.opentune.playback.MixerPort? = null

    /**
     * The USB device that a track of Android plays to, or null for another device. Tests put a USB
     * DAC of their own in its place.
     */
    @androidx.annotation.VisibleForTesting
    @Volatile var routedDac: (
        android.media.AudioTrack
    ) -> io.github.yyan115.opentune.playback.Dac? =
        io.github.yyan115.opentune.playback.OutputReads::usbDac

    /** The USB DACs that Android reported, for the moments in which it gives no answer. */
    val reportedDacs = io.github.yyan115.opentune.playback.ReportedDacs()

    /** Whether a music video plays now. The player of the songs is paused then. */
    @Volatile var videoPlays = false

    /**
     * Whether the song that stopped is tried again within seconds, after a failure of the decoder
     * or of the sound output. The screen has nothing to tell then. It is used on the main thread.
     */
    var triesSongAgain = false

    /** Whether a song plays now. The player of a music video is paused then. */
    @Volatile var songPlays = false
    val library by lazy {
        LibraryStore(this).also { it.repaired = { val _ = account.libraryIsBack() } }
    }

    /**
     * Work that has to finish after the player service ended, such as the record of the last play
     * of a song. Its jobs run off the main thread.
     */
    val background =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + libraryGuard({ debugLog }))
    val updates by lazy {
        io.github.yyan115.opentune.data.UpdateChecker(http, { detail, cause ->
            debugLog.fault(io.github.yyan115.opentune.data.Fault.UPDATE_CHECK_FAILED, detail, cause)
        })
    }
    val http by lazy {
        AppHttp.builder()
            .addInterceptor(io.github.yyan115.opentune.data.RequestLog({ debugLog }))
            .addInterceptor { chain ->
                val signIn = chain.request()
                    .tag(io.github.yyan115.opentune.core.SignInRequest::class.java) != null
                if (settings.state.value.offline && !signIn) {
                    throw java.io.IOException("Offline mode is enabled")
                }
                chain.proceed(chain.request())
            }.build()
    }
    private val tidalOfTheApp by lazy {
        TidalClient(sessions::identity, sessions, http, locale = ::tidalLocale)
            .also(::followSignIns)
    }
    private var tidalReplacement: TidalClient? = null
    val tidal: TidalClient get() = tidalReplacement ?: tidalOfTheApp

    /**
     * For tests of the app: sends the requests of the app to another service, such as a fake one on
     * the device. Null puts the client of the app back.
     */
    fun replaceTidal(client: TidalClient?) {
        tidalReplacement = client?.also(::followSignIns)
    }

    private fun followSignIns(client: TidalClient) {
        client.beforeSignIn = account::enter
        client.afterSignIn = downloads::goOn
        client.onLeftOut = {
            debugLog.fault(io.github.yyan115.opentune.data.Fault.LIST_ENTRY_LEFT_OUT, it)
        }
    }
    val importer by lazy { LocalImporter(this, library) }
    val scrobbler by lazy { io.github.yyan115.opentune.data.Scrobbler(this) }
    val exporter by lazy { OfflineExporter(this) }
    val downloadFiles by lazy { io.github.yyan115.opentune.data.DownloadFiles(this) }
    val downloads by lazy { io.github.yyan115.opentune.data.Downloads(this) }
    val folders by lazy { io.github.yyan115.opentune.data.LocalFolders(this) }
    val sources by lazy { AudioSources(this) }

    /** What the app keeps of the account of TIDAL, which a sign-out forgets. */
    val account by lazy { io.github.yyan115.opentune.data.AccountData(this) }

    /**
     * Counts the times that the device regained a network, so that screens can request again what
     * failed while it was away.
     */
    val networkEpoch = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Every loader of the covers takes the same object, because two on one folder damage it. */
    private val coverCache by lazy { coverFiles(this) }

    /** Coil asks for the loader of the covers when the first one is shown. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        coverLoader(context) { coverCache }

    override fun onCreate() {
        super.onCreate()
        applyPlaceholders()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            debugLog.crash(error)
            previous?.uncaughtException(thread, error)
        }
        debugLog.add(DebugLog.Category.APP, "started: version ${BuildConfig.VERSION_NAME}")
        Thread({
            try {
                io.github.yyan115.opentune.data.DebugReport.recordExits(this)
            } catch (error: RuntimeException) {
                debugLog.add(
                    DebugLog.Category.APP,
                    "exit reasons unreadable: ${DebugLog.describe(error)}"
                )
            }
        }, "exit-reasons").start()
        try {
            io.github.yyan115.opentune.data.SystemLog(this).start()
        } catch (error: RuntimeException) {
            debugLog.add(
                DebugLog.Category.APP,
                "system events not watched: ${DebugLog.describe(error)}"
            )
        }
        try {
            getSystemService(
                ConnectivityManager::class.java
            ).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    networkEpoch.value += 1
                }
            })
        } catch (error: RuntimeException) {
            debugLog.add(DebugLog.Category.NET, "network not watched: ${DebugLog.describe(error)}")
        }
        val _ = account.start()
        downloads.start()
        val _ = background.launch { library.pruneOldSongLists() }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyPlaceholders()
    }

    /** The core module cannot read resources, so the app hands it the translated stand-in texts. */
    private fun applyPlaceholders() {
        Placeholders.untitled = getString(R.string.placeholder_untitled)
        Placeholders.unknownArtist = getString(R.string.placeholder_unknown_artist)
    }
}

/** Why the audio output stopped for good, as the screen tells it. */
sealed interface OutputStop {
    /** The output stood still twice for a song. */
    data object Unresponsive : OutputStop

    /**
     * A bit-perfect connection to the USB DAC failed twice for a song, in the format of [label],
     * such as "24-bit 96 kHz".
     */
    data class BitPerfect(val label: String) : OutputStop

    /** Android offers no bit-perfect format of the USB DAC for a song in the format of [label]. */
    data class BitPerfectUnavailable(val label: String) : OutputStop

    /**
     * The phone returns a song in the format of [label] with fewer bits, so a bit-perfect
     * connection would carry less than the song holds.
     */
    data class BitPerfectReduced(val label: String) : OutputStop
}

/** The language and region for TIDAL page text, in the form that TIDAL expects. */
internal fun tidalLocale(locale: java.util.Locale = java.util.Locale.getDefault()): String =
    locale.language.ifBlank { "en" } + "_" + locale.country.ifBlank { "US" }
