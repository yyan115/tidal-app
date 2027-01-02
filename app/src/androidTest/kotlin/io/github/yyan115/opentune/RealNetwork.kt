package io.github.yyan115.opentune

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.fail
import org.junit.rules.ExternalResource

/**
 * The network that Android uses when a test begins, for a test that switches it off. The rule puts
 * it back. [kind] is its kind in the words of the debug log, and [wifi] the name of the Wi-Fi
 * network of an emulator.
 */
class RealNetwork : ExternalResource() {
    lateinit var kind: String
        private set
    private var wifi: String? = null
    private var off = false

    override fun before() {
        kind = kindNow() ?: throw AssertionError("The phone has no network with the internet")
        wifi = wifiName()
    }

    override fun after() = restore()

    /**
     * Joins the Wi-Fi of the emulator for a test that needs it. Android can leave it by itself and
     * use the mobile data, and then it does not always come back.
     */
    fun joinTheWifi() {
        if (kind == WIFI) return
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val log = (app as OpenTuneApp).debugLog
        val asked = System.currentTimeMillis()
        shell("svc wifi enable")
        for (name in EMULATOR_WIFI) shell("cmd wifi connect-network $name open")
        kind = WIFI
        if (!comesBack(seconds = 60)) {
            throw AssertionError(
                "The emulator does not join its Wi-Fi: ${shell("cmd wifi status")}"
            )
        }
        // Android tells the app a moment later, and a download that starts before finds no Wi-Fi.
        val end = System.currentTimeMillis() + 20_000
        while (log.entries().none { it.at >= asked && it.text.startsWith("network: $WIFI") }) {
            check(System.currentTimeMillis() < end) { "Android does not tell the app of its Wi-Fi" }
            Thread.sleep(20)
        }
        wifi = wifiName()
    }

    fun switchWifiOff() {
        off = true
        shell("svc wifi disable")
    }

    fun switchOff() {
        switchWifiOff()
        shell("svc data disable")
    }

    /**
     * Puts back the kind of network that Android used and waits for it, so that the tests after
     * this one have it. Android does not always join a Wi-Fi network again when Wi-Fi is switched
     * on. The network tests of Android join their network themselves for that reason, and so does
     * this with the network of the emulator. A network that stays away fails the test that switched
     * it off, where the tests after it would fail for a reason that is not theirs.
     *
     * Mobile data comes back after Wi-Fi. Android would use it until Wi-Fi is there and give it up
     * 30 seconds later, in the middle of another test, see [SettledNetwork].
     */
    fun restore() {
        if (!off) return
        if (kind == WIFI) shell("svc data disable")
        shell("svc wifi enable")
        if (kind != WIFI) shell("svc data enable")
        var back = comesBack(seconds = 30)
        if (!back && wifi != null) {
            shell("cmd wifi connect-network $wifi open")
            back = comesBack(seconds = 60)
        }
        shell("svc data enable")
        off = !back
        if (back) return
        fail(
            "The network did not come back after it was switched off. It was $kind, and Android now has ${kindNow() ?: "none that reaches the internet"}."
        )
    }

    private fun comesBack(seconds: Int): Boolean {
        val until = System.currentTimeMillis() + seconds * 1_000L
        while (System.currentTimeMillis() < until) {
            if (kindNow() == kind) return true
            Thread.sleep(500)
        }
        return false
    }

    companion object {
        const val WIFI = "Wi-Fi"

        /**
         * The Wi-Fi networks that emulators offer. They have no password, so a test can join them
         * by name.
         */
        private val EMULATOR_WIFI = setOf("AndroidWifi", "VirtWifi")

        @IgnorableReturnValue
        private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation()
            .uiAutomation.executeShellCommand(command).use { output ->
                ParcelFileDescriptor.AutoCloseInputStream(output).readBytes().decodeToString()
            }

        /** Null without a network that Android found to reach the internet. */
        private fun kindNow(): String? {
            val connectivity = InstrumentationRegistry.getInstrumentation().targetContext
                .getSystemService(ConnectivityManager::class.java)
            val capabilities =
                connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return null
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                return null
            }
            return when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WIFI
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> null
            }
        }

        /**
         * The name of the Wi-Fi network of an emulator that the phone is connected to. Null on a
         * phone, and before Android 11, which cannot tell.
         */
        private fun wifiName(): String? = Regex(
            "Wifi is connected to \"([^\"]+)\""
        ).find(shell("cmd wifi status"))?.groupValues?.get(1)?.takeIf { it in EMULATOR_WIFI }
    }
}
