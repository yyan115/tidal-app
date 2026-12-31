package io.github.yyan115.opentune

import android.net.ConnectivityManager
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.NetworkInfo
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkInfo

private const val WIFI_QUALITY = "HI_RES_LOSSLESS"
private const val MOBILE_QUALITY = "LOW"

/**
 * A VPN counts as a network that costs data unless its app says otherwise. So the quality follows
 * the network that the VPN runs over.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QualityBehindAVpnTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val tidal by lazy {
        val tone = Songs(folder.newFolder(), count = 1, seconds = 60)
        StreamingTidal(tone.file(tone.tracks[0].id).readBytes())
    }

    /** A network below a VPN, as [transport] and whether it [costs] data. */
    private data class Below(val transport: Int, val costs: Boolean)

    private val wifi = Below(TRANSPORT_WIFI, costs = false)
    private val hotspot = Below(TRANSPORT_WIFI, costs = true)
    private val mobile = Below(TRANSPORT_CELLULAR, costs = true)
    private var added = 0

    @Before fun connect() {
        tidal.connect(stage.app)
        stage.app.settings.update {
            it.copy(quality = AudioQuality.HI_RES_LOSSLESS, mobileQuality = AudioQuality.LOW)
        }
    }

    /** Puts the phone on a VPN that runs [over] kinds of network, with [below] listed. */
    // Robolectric lists a network only with the NetworkInfo that Android has deprecated.
    @Suppress("DEPRECATION")
    private fun vpn(over: List<Int>, below: List<Below>, costs: Boolean = true) {
        val manager = stage.app.getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(manager)
        shadow.setDefaultNetworkActive(true)
        manager.allNetworks.filter { it != manager.activeNetwork }.forEach(shadow::removeNetwork)
        for (network in below) {
            val added = ShadowNetwork.newInstance(100 + added++)
            val info = ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_DUMMY,
                0,
                true,
                NetworkInfo.State.CONNECTED
            )
            shadow.addNetwork(added, info)
            shadow.setNetworkCapabilities(
                added,
                networkOf(listOf(network.transport), network.costs)
            )
        }
        stage.onNetwork(over + TRANSPORT_VPN, costs)
    }

    /** The quality that a new song is read in. */
    private fun quality(number: Int): String {
        val song = StreamingTidal.songs(1, from = number)
        stage.play(song)
        stage.until("the song is read") { tidal.read.any { it.startsWith(song[0].id) } }
        return tidal.read.last { it.startsWith(song[0].id) }.substringAfter(' ')
    }

    private fun assertQualities(cases: List<Pair<() -> Unit, String>>) = assertEquals(
        cases.map { it.second },
        cases.mapIndexed { number, (network, _) ->
            network()
            quality(number)
        }
    )

    // Fixes: Wi-Fi audio quality used on a phone hotspot, and mobile quality on a network cable
    @Test fun aVpnAtHomeHasTheQualityOfWifi() = assertQualities(
        listOf({ vpn(listOf(TRANSPORT_WIFI), listOf(wifi)) } to WIFI_QUALITY)
    )

    // Fixes the kind (table): Wi-Fi audio quality used on a phone hotspot, and mobile quality on a network cable
    @Test fun theNetworkBelowAVpnDecides() = assertQualities(
        listOf(
            { vpn(listOf(TRANSPORT_WIFI), listOf(wifi, mobile)) } to WIFI_QUALITY,
            { vpn(listOf(TRANSPORT_CELLULAR), listOf(mobile)) } to MOBILE_QUALITY,
            { vpn(listOf(TRANSPORT_CELLULAR), listOf(wifi, mobile)) } to MOBILE_QUALITY,
            { vpn(listOf(TRANSPORT_WIFI), listOf(hotspot)) } to MOBILE_QUALITY,
            { vpn(listOf(TRANSPORT_WIFI), listOf(wifi), costs = false) } to WIFI_QUALITY
        )
    )

    @Test fun aVpnWhoseNetworkBelowIsNotKnownCountsAsWifiOnlyWhenItRunsOverWifi() = assertQualities(
        listOf(
            { vpn(listOf(TRANSPORT_WIFI), emptyList()) } to WIFI_QUALITY,
            { vpn(listOf(TRANSPORT_CELLULAR), emptyList()) } to MOBILE_QUALITY,
            { vpn(emptyList(), emptyList()) } to MOBILE_QUALITY,
            { vpn(emptyList(), listOf(wifi)) } to MOBILE_QUALITY
        )
    )
}
