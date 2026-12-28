package io.github.yyan115.opentune

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The networks of the tests tell the app what Android would tell it, once and in order. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PhoneNetworkTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val heard = mutableListOf<String>()

    private val listener = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            heard += if (wifi) "Wi-Fi" else "mobile"
        }

        override fun onLost(network: Network) {
            heard += "gone"
        }
    }

    @Test fun noOlderNewsComesAfterTheNewest() {
        PhoneNetwork.WIFI.use(app)
        shadowOf(Looper.getMainLooper()).idle()
        app.getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(listener)
        PhoneNetwork.MOBILE.use(app)
        PhoneNetwork.WIFI.use(app)
        tellThatTheNetworkWent(app)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("mobile", "Wi-Fi", "gone"), heard)
    }
}
