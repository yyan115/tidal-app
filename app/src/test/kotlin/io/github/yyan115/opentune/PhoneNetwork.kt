package io.github.yyan115.opentune

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/** The networks that a phone can use, with what Android says about each of them. */
enum class PhoneNetwork(private val transport: Int, private vararg val allowed: Int) {
    WIFI(
        NetworkCapabilities.TRANSPORT_WIFI,
        NetworkCapabilities.NET_CAPABILITY_INTERNET,
        NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        NetworkCapabilities.NET_CAPABILITY_NOT_METERED
    ),
    MOBILE(
        NetworkCapabilities.TRANSPORT_CELLULAR,
        NetworkCapabilities.NET_CAPABILITY_INTERNET,
        NetworkCapabilities.NET_CAPABILITY_VALIDATED
    ),

    /** Wi-Fi that asks for a login first, as in a hotel. */
    LOGIN_PAGE(
        NetworkCapabilities.TRANSPORT_WIFI,
        NetworkCapabilities.NET_CAPABILITY_INTERNET,
        NetworkCapabilities.NET_CAPABILITY_NOT_METERED
    ),
    NONE(NetworkCapabilities.TRANSPORT_WIFI);

    val capabilities: NetworkCapabilities
        get() = ShadowNetworkCapabilities.newInstance().also {
            shadowOf(it).addTransportType(transport)
            allowed.forEach(shadowOf(it)::addCapability)
        }
}

/**
 * Tells everyone who watches the network that it went, while Android still names it when it is
 * asked. A phone does that for a moment.
 */
fun tellThatTheNetworkWent(app: OpenTuneApp) {
    val manager = app.getSystemService(ConnectivityManager::class.java)
    val network = checkNotNull(manager.activeNetwork)
    shadowOf(manager).networkCallbacks.toList().forEach { it.onLost(network) }
}

/**
 * Tells everyone who watches the network that Android blocks it for the app. The network is there
 * and says so, as on a phone.
 */
fun tellThatTheNetworkIsBlocked(app: OpenTuneApp) {
    val manager = app.getSystemService(ConnectivityManager::class.java)
    val network = checkNotNull(manager.activeNetwork)
    shadowOf(manager).networkCallbacks.toList().forEach {
        it.onCapabilitiesChanged(network, manager.getNetworkCapabilities(network)!!)
        it.onBlockedStatusChanged(network, true)
    }
}

/** Puts the phone on this network and tells everyone who watches it, as Android does. */
fun PhoneNetwork.use(app: OpenTuneApp) {
    val manager = app.getSystemService(ConnectivityManager::class.java)
    val shadow = shadowOf(manager)
    val before = manager.activeNetwork
    shadow.setDefaultNetworkActive(this != PhoneNetwork.NONE)
    if (this == PhoneNetwork.NONE) {
        if (before != null) shadow.networkCallbacks.toList().forEach { it.onLost(before) }
        return
    }
    val now = checkNotNull(manager.activeNetwork)
    // Robolectric also tells of the change by a message to the main thread. That one can arrive
    // after later news, and the app would go by a network that is gone.
    shadow.setNetworkCallbacksEnabled(false)
    shadow.setNetworkCapabilities(now, capabilities)
    shadow.setNetworkCallbacksEnabled(true)
    shadow.networkCallbacks.toList().forEach {
        it.onAvailable(now)
        it.onCapabilitiesChanged(now, capabilities)
        it.onBlockedStatusChanged(now, false)
    }
}
