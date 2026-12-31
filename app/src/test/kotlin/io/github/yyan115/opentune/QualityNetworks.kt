package io.github.yyan115.opentune

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/** What Android says about a network of [transports], which [costs] data or not. */
fun networkOf(transports: List<Int>, costs: Boolean): NetworkCapabilities =
    ShadowNetworkCapabilities.newInstance().also { capabilities ->
        val shadow = shadowOf(capabilities)
        transports.forEach { shadow.addTransportType(it) }
        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (!costs) shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

/**
 * Puts the phone on a network of [transports], which [costs] data or not, and tells the app of it
 * as Android does.
 */
fun ServiceStage.onNetwork(transports: List<Int>, costs: Boolean) {
    val manager = app.getSystemService(ConnectivityManager::class.java)
    val shadow = shadowOf(manager)
    shadow.setDefaultNetworkActive(true)
    val now = checkNotNull(manager.activeNetwork)
    val capabilities = networkOf(transports, costs)
    shadow.setNetworkCallbacksEnabled(false)
    shadow.setNetworkCapabilities(now, capabilities)
    shadow.setNetworkCallbacksEnabled(true)
    shadow.networkCallbacks.toList().forEach {
        it.onAvailable(now)
        it.onCapabilitiesChanged(now, capabilities)
    }
    pass(100)
}
