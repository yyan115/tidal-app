package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.Downloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The downloads keep to the rule for the network by themselves. Android stops a job whose network
 * went away, and WorkManager ignores that stop when the job began while the app was in the
 * background. No stop comes in these tests, as on such a phone.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadNetworkTest {
    /** A network that a download with this rule may not use. */
    private data class Loss(val wifiOnly: Boolean, val network: PhoneNetwork) {
        val name get() = "${if (wifiOnly) "Wi-Fi only" else "any network"}, then $network"
    }

    private val losses = listOf(
        Loss(wifiOnly = true, PhoneNetwork.MOBILE),
        Loss(wifiOnly = true, PhoneNetwork.LOGIN_PAGE),
        Loss(wifiOnly = true, PhoneNetwork.NONE),
        Loss(wifiOnly = false, PhoneNetwork.LOGIN_PAGE),
        Loss(wifiOnly = false, PhoneNetwork.NONE)
    )

    private val more = (1..3).map { Track("271000$it", "More $it", "Network Artist") }

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    private fun stages(test: (DownloadStage) -> Unit) {
        for (segments in listOf(true, false)) {
            DownloadStage(segments, picked = false, renames = true).use(test)
        }
    }

    private fun DownloadStage.start(loss: Loss) {
        clear()
        app.settings.update { it.copy(downloadOnWifi = loss.wifiOnly) }
        queue()
    }

    private fun DownloadStage.requests() = places.count { it.startsWith("a request") }

    // Fixes: Downloads set to Wi-Fi only going on over mobile data
    // Fixes the kind (table): Downloads set to Wi-Fi only going on over mobile data
    @Test fun aSongMakesNoRequestAfterItsNetworkWentAtAnyPlace() = stages { stage ->
        stage.start(losses[0])
        stage.run()
        assertTrue("The song is not saved: ${stage.log()}", stage.saved)
        val places = stage.places.toList()
        for (number in places.indices) {
            // Each place has another loss than the one before it, which covers every loss at a
            // request, at a percent and at a call to the storage in a fifth of the time.
            val loss = losses[number % losses.size]
            val name = "${loss.name} at ${places[number]} ($number)"
            stage.start(loss)
            var before = 0
            stage.run {
                if (it == number) {
                    before = stage.requests()
                    stage.network = loss.network
                }
            }
            assertEquals("Requests after the loss: $name", before, stage.requests())
            assertEquals("Songs that failed: $name", 0, stage.app.downloads.list.failed())
            assertTrue("$name: the song is lost", stage.saved || stage.waits)
            if (stage.waits) {
                assertEquals(name, ListenableWorker.Result.retry(), stage.result)
                stage.network = PhoneNetwork.WIFI
                stage.run()
            }
            assertEquals("With the network again: $name", emptyList<String>(), stage.wrong())
            val told = "${stage.result}, places ${stage.places}, ${stage.log()}"
            assertTrue("With the network again: $name, $told", stage.saved)
        }
    }

    // Fixes: Waiting downloads failing one after another while there is no network
    // Fixes the kind (table): Waiting downloads failing one after another while there is no network
    @Test fun aQueueWaitsWithAllOfItsSongsForItsNetworkHoweverOftenItIsTried() = stages { stage ->
        for (loss in losses) {
            stage.start(loss)
            val _ = stage.app.downloads.list.add(more.map { Download(it) })
            stage.network = loss.network
            repeat(8) {
                stage.run()
                assertEquals(loss.name, ListenableWorker.Result.retry(), stage.result)
            }
            assertEquals("Songs that failed: ${loss.name}", 0, stage.app.downloads.list.failed())
            assertEquals(loss.name, 1 + more.size, stage.app.downloads.list.waiting())
            assertEquals("Requests: ${loss.name}", 0, stage.requests())
            stage.network = PhoneNetwork.WIFI
            stage.run()
            assertEquals(loss.name, 0, stage.app.downloads.list.waiting())
            assertEquals(ListenableWorker.Result.success(), stage.result)
        }
    }

    @Test fun aNetworkThatGoesForAMomentAgainAndAgainTakesNoTryFromTheSong() = stages { stage ->
        for (loss in losses) {
            stage.start(loss)
            var left = 3 * DownloadRetry.TRIES
            var runs = 0
            while (stage.waits && runs++ < 3 * DownloadRetry.TRIES) {
                stage.run {
                    if (stage.places[it].startsWith("a request") && left-- > 0) {
                        stage.network = loss.network
                        stage.network = PhoneNetwork.WIFI
                    }
                }
            }
            assertTrue("${loss.name}: ${stage.log()}", stage.saved)
            assertEquals(loss.name, emptyList<String>(), stage.wrong())
        }
    }

    // Fixes: Downloads set to Wi-Fi only going on over mobile data
    @Test fun aNetworkThatWentIsNotUsedWhileAndroidStillNamesIt() = stages { stage ->
        for (loss in losses) {
            stage.start(loss)
            var before = 0
            stage.run {
                if (before == 0 && stage.places[it].startsWith("a request")) {
                    before = stage.requests()
                    tellThatTheNetworkWent(stage.app)
                }
            }
            assertEquals(loss.name, before, stage.requests())
            assertEquals(loss.name, ListenableWorker.Result.retry(), stage.result)
            // A job that starts in that moment asks Android, which still names the network.
            var requests = 0
            stage.run { if (stage.places[it].startsWith("a request")) requests++ }
            assertEquals("Requests of the next run: ${loss.name}", 0, requests)
            assertEquals(loss.name, ListenableWorker.Result.retry(), stage.result)
            stage.network = PhoneNetwork.WIFI
            stage.run()
            assertTrue("${loss.name}: ${stage.log()}", stage.saved)
        }
    }

    // Fixes: Download going on over mobile data after the switch to Wi-Fi only
    // Fixes the kind (table): Download going on over mobile data after the switch to Wi-Fi only
    @Test fun aSwitchToWiFiOnlyStopsTheSongThatArrivesOverMobileData() {
        for (segments in listOf(true, false)) {
            DownloadStage(segments, picked = false, renames = true).use(::switchDuringASong)
        }
    }

    private fun switchDuringASong(stage: DownloadStage) {
        stage.clear()
        stage.network = PhoneNetwork.MOBILE
        stage.queue()
        var before = 0
        stage.run {
            val audio = stage.places[it].startsWith("a request for s")
            if (before == 0 && audio) {
                before = stage.requests()
                stage.app.settings.update { settings -> settings.copy(downloadOnWifi = true) }
            }
        }
        assertTrue("The song made no request for its audio: ${stage.places}", before > 0)
        assertEquals("Requests after the switch", before, stage.requests())
        assertEquals("Songs that failed", 0, stage.app.downloads.list.failed())
        assertTrue("The song does not wait: ${stage.log()}", stage.waits && !stage.saved)
        stage.network = PhoneNetwork.WIFI
        stage.run()
        assertTrue("${stage.log()}", stage.saved)
        assertEquals(emptyList<String>(), stage.wrong())
    }

    @Test fun anEmptyQueueNeedsNoNetwork() = stages { stage ->
        stage.clear()
        stage.network = PhoneNetwork.NONE
        stage.run()
        assertEquals(ListenableWorker.Result.success(), stage.result)
    }

    private val manager
        get() = WorkManager.getInstance(ApplicationProvider.getApplicationContext())

    private fun job() = manager.getWorkInfosForUniqueWork(Downloads.WORK).get()
        .singleOrNull { !it.state.isFinished }

    /**
     * WorkManager lets a job wait ten seconds more after each of its starts. A new job begins
     * without that count.
     */
    @Test fun aLossOfTheNetworkIsFollowedByANewJobAndAJobWithoutANetworkIsNot() = stages { stage ->
        for (loss in losses) {
            stage.start(loss)
            manager.cancelUniqueWork(Downloads.WORK).result.get()
            for (time in 1..3) {
                val before = job()?.id
                stage.network = PhoneNetwork.WIFI
                stage.run {
                    if (stage.places[it].startsWith("a request")) stage.network = loss.network
                }
                val name = "${loss.name}, loss $time"
                assertEquals(name, ListenableWorker.Result.retry(), stage.result)
                val after = checkNotNull(job()) { "No new job: $name" }
                assertNotEquals(name, before, after.id)
                assertEquals(name, 0, after.runAttemptCount)
                assertTrue(name, after.initialDelayMillis in 1..DownloadRetry.WAIT_SECONDS * 1_000)
                stage.run()
                assertEquals("The network was not there: $name", after.id, job()?.id)
            }
        }
        manager.cancelUniqueWork(Downloads.WORK).result.get()
    }

    @Test fun anAppThatMayNotUseTheNetworkMakesNoRequest() = stages { stage ->
        stage.start(losses[0])
        stage.run()
        val places = stage.places.toList()
        for (number in places.indices.filter { places[it].startsWith("a request") }) {
            stage.start(losses[0])
            manager.cancelUniqueWork(Downloads.WORK).result.get()
            val name = "${places[number]} ($number)"
            var before = 0
            var arrived = 0
            stage.run {
                if (it == number) {
                    before = stage.requests()
                    arrived = stage.sent
                    tellThatTheNetworkIsBlocked(stage.app)
                }
            }
            assertEquals("Requests of a blocked app: $name", before, stage.requests())
            assertEquals(name, ListenableWorker.Result.retry(), stage.result)
            // WorkManager can start a job at once whose network is only blocked, so its count of
            // the starts goes on until something arrives.
            assertEquals("A new job: $name", arrived > 0, job() != null)
            stage.network = PhoneNetwork.WIFI
            stage.run()
            assertTrue("$name: ${stage.log()}", stage.saved)
        }
        manager.cancelUniqueWork(Downloads.WORK).result.get()
    }
}
