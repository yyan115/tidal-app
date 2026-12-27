package io.github.yyan115.opentune.data

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp

/**
 * The network of a run of the downloads, which follows the rule that its job was queued with.
 *
 * Android starts a job on a network of its rule and stops it when that network goes, but the stop
 * does not always arrive. Android 12 and later refuse the notification of a job that starts while
 * the app is in the background. WorkManager has marked the job as one with a notification by then,
 * and it ignores every stop of such a job. So the run asks for the network before each song, and
 * [interrupt] is called when the network goes in the middle of one.
 */
@UnstableApi
class DownloadNetwork(
    private val app: OpenTuneApp,
    private val wifiOnly: Boolean,
    private val interrupt: () -> Unit
) : ConnectivityManager.NetworkCallback(),
    AutoCloseable {
    private val manager = app.getSystemService(ConnectivityManager::class.java)
    private var watched = false

    // What Android has told last, if it has told anything. No network has no capabilities.
    private var told = false
    private var capabilities: NetworkCapabilities? = null
    private var blocked = false
    private var fitted = false

    /** Whether the network went away since [fits] was asked. */
    @Volatile var lost = false
        private set

    /**
     * Whether the network of the rule was there and went away. A network that Android only blocks
     * for the app did not go, and a job that waits for it can begin at once.
     */
    val went: Boolean @Synchronized get() = fitted && !blocked

    /** What the run waits for, for the debug log. */
    val missing get() = if (wifiOnly) "no unmetered network" else "no network"

    init {
        try {
            manager.registerDefaultNetworkCallback(this)
            watched = true
        } catch (error: RuntimeException) {
            // The network is still asked before each song.
            app.debugLog.add(
                DebugLog.Category.NET,
                "network not watched by the downloads: ${DebugLog.describe(error)}"
            )
        }
    }

    /**
     * Whether the network that Android uses now allows a download. Android can name a network for a
     * moment after it told that the network is gone, and a transfer can break off before it tells.
     * So what it told and what it answers both have to fit.
     */
    fun fits(): Boolean {
        lost = false
        val fits = toldFits() && DownloadRequests.allows(
            manager.getNetworkCapabilities(manager.activeNetwork),
            wifiOnly
        )
        if (fits) synchronized(this) { fitted = true }
        return fits
    }

    @Synchronized
    private fun toldFits() = !told || (!blocked && DownloadRequests.allows(capabilities, wifiOnly))

    private fun hear(change: () -> Unit) {
        synchronized(this) {
            told = true
            change()
        }
        if (!toldFits()) {
            lost = true
            interrupt()
        }
    }

    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
        hear { this.capabilities = capabilities }

    override fun onLost(network: Network) = hear { capabilities = null }

    override fun onBlockedStatusChanged(network: Network, blocked: Boolean) =
        hear { this.blocked = blocked }

    override fun close() {
        if (watched) manager.unregisterNetworkCallback(this)
    }
}
