package io.github.yyan115.opentune

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.AudioQuality
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager

/**
 * Android 11 can refuse the app what it asks about the network, for as long as its process runs,
 * after a change of the proxy that reached the process while it started.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ConnectivityRefusedTest.Refusing::class])
class ConnectivityRefusedTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val folder = TemporaryFolder()

    @get:Rule(order = 2)
    val stage = ServiceStage()

    @Test fun aSongOfTidalPlaysInTheQualityForMobileData() {
        val tone = Songs(folder.newFolder(), count = 1, seconds = 60)
        val tidal = StreamingTidal(tone.file(tone.tracks[0].id).readBytes())
        tidal.connect(stage.app)
        stage.app.settings.update {
            it.copy(quality = AudioQuality.HI_RES_LOSSLESS, mobileQuality = AudioQuality.LOW)
        }
        val song = StreamingTidal.songs(1)[0]
        stage.play(listOf(song))
        assertTrue("TIDAL was asked ${tidal.asked}", "${song.id} LOW" in tidal.asked)
    }

    @Test fun aDownloadOverAnyNetworkRuns() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext()
        )
        DownloadStage(segments = true, picked = false, renames = true).use { download ->
            download.app.settings.update { it.copy(downloadOnWifi = false) }
            download.queue()
            download.run()
            assertTrue("The song is not saved: ${download.log()}", download.saved)
        }
    }

    @Implements(ConnectivityManager::class)
    class Refusing : ShadowConnectivityManager() {
        private var asked = 0

        @Implementation
        public override fun getNetworkCapabilities(network: Network?): NetworkCapabilities {
            // Work that asks again and again would go on for ever, so it ends the test.
            if (++asked > MOST_QUESTIONS) throw AssertionError("Asked $asked times in one test")
            throw SecurityException("Package android does not belong to 10000")
        }

        private companion object {
            const val MOST_QUESTIONS = 10_000
        }
    }
}
