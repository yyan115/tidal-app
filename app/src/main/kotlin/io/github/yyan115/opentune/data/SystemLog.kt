package io.github.yyan115.opentune.data

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp

/**
 * Writes what Android does to the app into the debug log: the network, the screen of the app, battery saving, idle and low memory. While a screen
 * of the app shows, a frozen screen is written too.
 */
@UnstableApi
class SystemLog(private val app: OpenTuneApp) {
    private var network = ""
    private var screens = 0
    private val freezes = FreezeWatch(
        post = { android.os.Handler(android.os.Looper.getMainLooper()).post(it) },
        mainStack = { android.os.Looper.getMainLooper().thread.stackTrace },
        fault = { app.debugLog.fault(Fault.SCREEN_FROZEN, it) },
        line = ::add
    )

    fun start() {
        watchNetwork()
        watchScreens()
        watchPower()
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // The level that says that the app left the screen says nothing about memory.
                if (level !=
                    ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                ) {
                    add("memory trim requested: level $level")
                }
            }
            override fun onConfigurationChanged(newConfig: Configuration) {}

            @Deprecated("Android asks through onTrimMemory")
            override fun onLowMemory() = add("memory low")
        })
    }

    private fun add(text: String) = app.debugLog.add(DebugLog.Category.APP, text)

    private fun watchNetwork() {
        fun seen(next: String) {
            if (next == network) return
            network = next
            app.debugLog.add(DebugLog.Category.NET, "network: $next")
        }
        app.getSystemService(
            ConnectivityManager::class.java
        ).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) = seen(DebugReport.network(networkCapabilities))
            override fun onLost(network: Network) = seen("none")
        })
    }

    private fun watchScreens() =
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (screens++ ==
                    0
                ) {
                    add("app in foreground")
                    freezes.start()
                }
            }

            // A turn of the phone stops one screen and starts the next, which is no change.
            override fun onActivityStopped(activity: Activity) {
                if (--screens == 0 &&
                    !activity.isChangingConfigurations
                ) {
                    add("app in background")
                    freezes.stop()
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

    private fun watchPower() {
        val power = app.getSystemService(PowerManager::class.java)
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).apply {
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(
            app,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action ==
                        PowerManager.ACTION_POWER_SAVE_MODE_CHANGED
                    ) {
                        add("battery saver ${DebugReport.onOff(power.isPowerSaveMode)}")
                    } else {
                        add("device idle ${DebugReport.onOff(power.isDeviceIdleMode)}")
                    }
                }
            },
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }
}
