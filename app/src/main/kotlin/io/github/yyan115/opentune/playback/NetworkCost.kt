package io.github.yyan115.opentune.playback

import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** The kinds of network that a VPN can run over. */
private val CARRIERS = listOf(
    NetworkCapabilities.TRANSPORT_WIFI,
    NetworkCapabilities.TRANSPORT_CELLULAR,
    NetworkCapabilities.TRANSPORT_ETHERNET,
    NetworkCapabilities.TRANSPORT_BLUETOOTH
)

private fun NetworkCapabilities.costsNoData() =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

/**
 * Whether songs may be read over the network of now as over Wi-Fi: it costs no data. Android takes
 * a VPN for a network that costs data unless the app of the VPN says otherwise, also on the Wi-Fi
 * of a home. So for a VPN the networks below it decide. When Android names none of them, a VPN over
 * Wi-Fi counts as Wi-Fi.
 */
fun ConnectivityManager.readsForFree(): Boolean {
    val network = getNetworkCapabilities(activeNetwork) ?: return false
    if (network.costsNoData()) return true
    if (!network.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
    val below = below(network)
    if (below.isEmpty()) return network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    return below.all { it.costsNoData() }
}

/**
 * The networks that [vpn] runs over. Android gives the capabilities of a VPN the kinds of those
 * networks and does not name the networks themselves.
 */
private fun ConnectivityManager.below(vpn: NetworkCapabilities): List<NetworkCapabilities> {
    // A watch of all networks would tell the same, and this question is asked at one moment.
    @Suppress("DEPRECATION")
    val networks = allNetworks
    return networks.mapNotNull(::getNetworkCapabilities).filter { other ->
        !other.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            other.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            CARRIERS.any { vpn.hasTransport(it) && other.hasTransport(it) }
    }
}
