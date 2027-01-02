package io.github.yyan115.opentune.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CopyOnWriteArraySet

/**
 * What Android told last about the network of the app. One watch lasts as long as the app. A watch
 * that begins right after a loss hears nothing of that loss, and Android can still name the lost
 * network when it is asked.
 */
@UnstableApi
class NetworkWatch(private val context: Context, private val log: DebugLog) :
    ConnectivityManager.NetworkCallback() {
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private var watching = false

    // What Android has told last, if it has told anything. No network has no capabilities.
    private var told = false
    private var capabilities: NetworkCapabilities? = null

    /** What Android has told last of the network, or null when it told of none. */
    val last: NetworkCapabilities?
        @Synchronized get() = capabilities

    /** Whether Android blocks the network for the app, as it does to save power. */
    var blocked = false
        @Synchronized get
        private set

    /** Begins to watch, unless it does already. */
    @Synchronized
    fun start() {
        if (watching) return
        try {
            context.getSystemService(ConnectivityManager::class.java)
                .registerDefaultNetworkCallback(this)
            watching = true
        } catch (error: RuntimeException) {
            // The network is still asked before each song.
            log.add(
                DebugLog.Category.NET,
                "network not watched by the downloads: ${DebugLog.describe(error)}"
            )
        }
    }

    /** Calls [listener] after each change until [ignore] is called with it. */
    fun listen(listener: () -> Unit) {
        val _ = listeners.add(listener)
        start()
    }

    fun ignore(listener: () -> Unit) {
        val _ = listeners.remove(listener)
    }

    /** Whether what Android told last allows a download. It does as long as nothing was told. */
    @Synchronized
    fun allows(wifiOnly: Boolean) =
        !told || (!blocked && DownloadRequests.allows(capabilities, wifiOnly))

    private fun hear(change: () -> Unit) {
        synchronized(this) {
            told = true
            change()
        }
        listeners.forEach { it() }
    }

    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
        hear { this.capabilities = capabilities }

    override fun onLost(network: Network) = hear { capabilities = null }

    override fun onBlockedStatusChanged(network: Network, blocked: Boolean) =
        hear { this.blocked = blocked }
}
