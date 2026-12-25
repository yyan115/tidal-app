package io.github.yyan115.opentune.data

import android.net.NetworkCapabilities
import androidx.media3.common.util.UnstableApi
import androidx.work.NetworkType
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Track

/** The rules of downloads. The player service and the screens share them. */
@UnstableApi
object DownloadRequests {
    /** Automatic downloads stop when less space than this is free. */
    const val MIN_FREE_BYTES_FOR_AUTOMATIC_DOWNLOAD = 2L * 1024 * 1024 * 1024

    /** The network that a download needs: an unmetered one, such as Wi-Fi, or any connection. */
    fun networkTypeFor(wifiOnly: Boolean): NetworkType =
        if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

    /**
     * Whether a download may use the network with these [capabilities], or null for no network.
     * WorkManager asks for the same ones for the types of [networkTypeFor].
     */
    fun allows(capabilities: NetworkCapabilities?, wifiOnly: Boolean): Boolean =
        capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            (
                !wifiOnly || capabilities.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                )
                )

    /** Whether the free storage allows an automatic download. */
    fun hasRoom(app: OpenTuneApp): Boolean =
        app.filesDir.usableSpace >= MIN_FREE_BYTES_FOR_AUTOMATIC_DOWNLOAD

    /**
     * Downloads a track that just counted as played, when the listener turned that option on. A
     * local file, a track that is on the device already and every case without an account or with
     * offline mode on are left out.
     */
    fun afterPlay(app: OpenTuneApp, track: Track) {
        val settings = app.settings.state.value
        val account = app.tidal.accountId
        if (!settings.downloadPlayed || settings.offline || !app.tidal.signedIn || track.isFile ||
            !hasRoom(app)
        ) {
            return
        }
        if (app.library.get(track.id)?.onDevice == true) return
        app.downloads.add(listOf(track))
        // The last song can count as played during a sign-out, which has emptied the queue then.
        if (app.tidal.accountId != account) app.downloads.cancel(track.id)
    }
}
