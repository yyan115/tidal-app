package io.github.yyan115.opentune

import android.net.ConnectivityManager
import android.net.NetworkCapabilities.NET_CAPABILITY_FOREGROUND
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Waits until the device has one network and gives up no other. When Android changes to a better
 * network, it keeps the one before for 30 seconds. On Android 10 WorkManager stops a job that runs
 * when any network goes, also when the job has another one, and starts it again up to ten seconds
 * later (IndividualNetworkCallback in its WorkConstraintsTracker). A song that a test downloads at
 * that moment is stopped for a reason that is not the test. From Android 11 on WorkManager follows
 * only the network that Android uses.
 *
 * scripts/ensure_network.sh connects Wi-Fi before mobile data, so that the emulator of the checks
 * gives no network up and nothing waits here.
 */
object SettledNetwork {
    private const val LIMIT_MILLIS = 40_000L

    fun await() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
        val end = SystemClock.elapsedRealtime() + LIMIT_MILLIS
        var others = others()
        while (others.isNotEmpty()) {
            if (SystemClock.elapsedRealtime() > end) {
                throw AssertionError("Android keeps a second network after 40 s: $others")
            }
            Thread.sleep(100)
            others = others()
        }
    }

    /**
     * The networks that an app may use beside the one that Android uses. A network that Android
     * only holds ready, such as mobile data beside Wi-Fi, is in the background and none of them.
     */
    // The callback that takes the place of the list tells of one network after another, and it
    // does not say when it has told of all.
    @Suppress("DEPRECATION")
    private fun others(): List<String> {
        val manager = InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ConnectivityManager::class.java)
        val used = manager.activeNetwork
        return manager.allNetworks.filter { it != used }
            .mapNotNull(manager::getNetworkCapabilities)
            .filter {
                it.hasCapability(NET_CAPABILITY_INTERNET) &&
                    it.hasCapability(NET_CAPABILITY_FOREGROUND)
            }.map { it.toString() }
    }
}
