package io.github.yyan115.opentune

import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.browser.customtabs.CustomTabsIntent
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import io.github.yyan115.opentune.SeenServers.Way
import io.github.yyan115.opentune.core.BrokenAnswersTest
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.openOrLog
import io.github.yyan115.opentune.playback.VideoPlayback
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runner.Runner
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.junit.runner.notification.RunNotifier

/**
 * The checks that every device test passes see each way in which the app can reach a server, and
 * none of the ways leaves the device. A test asks for a host that it may not reach, takes it out of
 * what the checks have seen, so that they do not fail the test itself, and asserts that they saw
 * it. The names end with invalid, a domain that never exists.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DeviceChecksTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp

    @Before fun goOnline() {
        app.settings.update { it.copy(offline = false) }
    }

    /** The servers since the last call that the test may not reach. */
    private fun refused(way: Way = Way.CONNECTION) =
        DeviceChecks.servers.take().filter { !it.allowed && it.way == way }.map { it.host }

    private fun get(url: String) {
        val _ = runCatching {
            app.http.newCall(Request.Builder().url(url).build()).execute().close()
        }
    }

    @Test fun aRequestOfTheClientOfTheAppIsSeen() {
        get("https://planted-client.invalid/")
        assertEquals(listOf("planted-client.invalid"), refused())
    }

    @Test fun aServerOfTheListIsForTheTestsWithRealServersOnly() {
        val failure = runCatching {
            app.http.newCall(Request.Builder().url("https://api.tidal.com/v1/").build()).execute()
        }.exceptionOrNull()
        assertTrue("$failure", failure is ConnectException)
        assertEquals(listOf("api.tidal.com"), refused())
        assertFalse("This test has none", DeviceChecks.servers.realOnes)
        assertTrue(LiveServiceTest::class.java.isAnnotationPresent(RealServers::class.java))
    }

    @Test fun gitHubAndTheCoversOfTidalAreOnTheDevice() {
        val cover = "https://${StandIns.COVERS}/images/aa/bb/cc/dd/ee/160x160.jpg"
        val request = ImageRequest.Builder(context).data(cover)
            .diskCachePolicy(CachePolicy.DISABLED).memoryCachePolicy(CachePolicy.DISABLED).build()
        val drawn = runBlocking { SingletonImageLoader.get(context).execute(request) }
        assertEquals("${(drawn as? ErrorResult)?.throwable}", 64, drawn.image?.width)
        // The client of Android, which carries the music videos, as well.
        val library = URI("https://${StandIns.GITHUB}/repos").toURL().openConnection()
        assertEquals(200, (library as HttpsURLConnection).responseCode)
        library.disconnect()
        val requests = listOf(cover.removePrefix("https://"), "${StandIns.GITHUB}/repos")
        assertEquals(requests, StandIns.servers.requests.toList())
        assertEquals(emptyList<String>(), DeviceChecks.servers.take().map { it.host })
    }

    @Test fun aStreamOfThePlayerOfTheSongsIsSeen() {
        val source = app.sources.dataSource().createDataSource()
        val _ =
            runCatching { source.open(DataSpec(Uri.parse("https://planted-song.invalid/a.flac"))) }
        source.close()
        assertEquals(listOf("planted-song.invalid"), refused())
    }

    @Test fun aStreamOfThePlayerOfTheMusicVideosIsSeen() {
        lateinit var video: VideoPlayback
        // The player asks a few times more before it gives up, and after that it asks no more.
        val gaveUp = CountDownLatch(1)
        instrumentation.runOnMainSync {
            video = VideoPlayback(app, DebugLog.Song("1", "Planted video"), gaveUp::countDown)
            video.player.setMediaItem(MediaItem.fromUri("https://planted-video.invalid/v.m3u8"))
            video.player.prepare()
        }
        val ended = gaveUp.await(20, TimeUnit.SECONDS)
        instrumentation.runOnMainSync { video.release() }
        assertTrue("The player gives up", ended)
        assertEquals(listOf("planted-video.invalid"), refused())
    }

    // The image loader asks the servers of TIDAL only, see PictureAddress.
    @Test fun aPictureOfTheImageLoaderIsSeen() {
        val request = ImageRequest.Builder(context).data("https://planted-cover.tidal.com/c.jpg")
            .build()
        runBlocking { SingletonImageLoader.get(context).execute(request) }
        assertEquals(listOf("planted-cover.tidal.com"), refused())
    }

    @Test fun aLibraryWithTheClientOfAndroidIsSeen() {
        val connection = URI("https://planted-library.invalid/").toURL().openConnection()
        val _ = runCatching { (connection as HttpURLConnection).responseCode }
        assertEquals(listOf("planted-library.invalid"), refused())
    }

    /**
     * The client of Android tries the direct way after a proxy that it cannot use. The server at
     * the end of that way answers nothing, so a client that gets there gives up after ten seconds.
     */
    @Test fun aLibraryWithTheClientOfAndroidGoesNoOtherWayAfterItWasRefused() {
        // This name of the device is none of the servers of a test, and no network is asked for it.
        ServerSocket(0, 1, InetAddress.getByName("::1")).use { server ->
            server.soTimeout = 500
            for (scheme in listOf("https", "http")) {
                val address = URI("$scheme://ip6-localhost:${server.localPort}/").toURL()
                val client = address.openConnection() as HttpURLConnection
                client.connectTimeout = 10_000
                client.readTimeout = 10_000
                val answer = runCatching { client.responseCode }
                assertThrows("$scheme gave $answer", SocketTimeoutException::class.java) {
                    server.accept().close()
                }
            }
        }
        assertEquals(listOf("ip6-localhost"), refused())
    }

    /**
     * What the checks have seen of a socket of a library. StrictMode leaves out a report that has
     * the same stack as one of the last second, also when an earlier run of the test made it. So
     * this opens a socket until one is reported.
     */
    private fun seenSockets(): List<String> {
        val end = SystemClock.uptimeMillis() + 5_000
        var seen: List<String>
        do {
            val _ = openSocket(0)
            seen = refused(Way.SOCKET)
            if (seen.isEmpty()) SystemClock.sleep(50)
        } while (seen.isEmpty() && SystemClock.uptimeMillis() < end)
        return seen
    }

    @Test fun aLibraryWithASocketOfItsOwnIsSeen() {
        assertEquals(1, seenSockets().size)
    }

    /** Opens a socket below [depth] calls, so that each depth is a report of its own. */
    private fun openSocket(depth: Int): Throwable? = if (depth > 0) {
        openSocket(depth - 1)
    } else {
        runCatching {
            // Nothing listens on the port, so the answer comes at once, and a limit of time would
            // turn a stop of the phone into an error of the watch.
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", 9)) }
        }.exceptionOrNull()
    }

    @Test fun socketsOfManyThreadsAtOnceBreakNeitherTheThreadsNorTheWatch() {
        val errors = ConcurrentLinkedQueue<Throwable>()
        val start = CountDownLatch(1)
        val threads = (0 until 8).map { number ->
            thread {
                start.await()
                for (turn in 0 until 25) {
                    openSocket(number * 25 + turn)?.takeIf { it !is ConnectException }
                        ?.let(errors::add)
                }
            }
        }
        start.countDown()
        threads.forEach(Thread::join)
        assertEquals("Errors of the watch", emptyList<Throwable>(), errors.toList())
        val _ = refused(Way.SOCKET)
        assertEquals("A socket after them", 1, seenSockets().size)
    }

    @Test fun aPageInTheBrowserIsSeen() {
        // A monitor sees only what the ones before it let through, so this one sees a page that
        // would open.
        val opened = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent) = Instrumentation.ActivityResult(0, null)
        }
        instrumentation.addMonitor(opened)
        try {
            val tab = CustomTabsIntent.Builder().build()
            tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            tab.launchUrl(context, Uri.parse("https://planted-tab.invalid/"))
            for (page in listOf("https://planted-page.invalid/", "https://github.com/yyan115")) {
                context.openOrLog(
                    Intent(Intent.ACTION_VIEW, Uri.parse(page))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    "planted page"
                )
            }
        } finally {
            instrumentation.removeMonitor(opened)
        }
        assertEquals("No page opens", 0, opened.hits)
        assertEquals(listOf("planted-tab.invalid", "planted-page.invalid"), refused(Way.PAGE))
    }

    @Test fun theFakeServerOfATestIsLeftOut() {
        val server = promptServer()
        server.enqueue(MockResponse().setBody("ok"))
        server.start()
        try {
            app.http.newCall(Request.Builder().url(server.url("/")).build()).execute().use {
                assertEquals("ok", it.body.string())
            }
            assertEquals(emptyList<String>(), DeviceChecks.servers.take().map { it.host })
        } finally {
            server.shutdown()
        }
    }

    /** In a test with real servers, which this one is only for the notes that it takes itself. */
    @Test fun theScrobblingServerThatTheListenerTypedIsAllowedWhileItIsSet() {
        val servers = DeviceChecks.servers
        servers.realOnes = true
        try {
            app.settings.update { it.copy(scrobbleServer = "https://planted-scrobble.invalid") }
            servers.note("planted-scrobble.invalid", Way.CONNECTION)
            assertEquals(emptyList<String>(), refused())
            app.settings.update { it.copy(scrobbleServer = "https://api.listenbrainz.org") }
            servers.note("planted-scrobble.invalid", Way.CONNECTION)
            assertEquals(listOf("planted-scrobble.invalid"), refused())
        } finally {
            servers.realOnes = false
        }
    }

    /** The failures of a test with the name connects that does [work], run with the checks. */
    private fun failures(work: () -> Unit): List<Failure> {
        val test = Description.createTestDescription("Planted", "connects")
        val failures = mutableListOf<Failure>()
        val results = RunNotifier()
        results.addListener(object : RunListener() {
            override fun testFailure(failure: Failure) {
                failures += failure
            }
        })
        val runner = object : Runner() {
            override fun getDescription() = test

            override fun run(notifier: RunNotifier) {
                notifier.fireTestStarted(test)
                work()
                notifier.fireTestFinished(test)
            }
        }
        CheckedRunner(runner).run(results)
        return failures
    }

    @Test fun aTestThatReachesAnotherHostFailsWithTheHostAndItsOwnName() {
        assertEquals(0, failures {}.size)
        val failure = failures { get("https://planted-test.invalid/") }.single()
        assertEquals("connects(Planted)", failure.description.displayName)
        for (part in listOf("planted-test.invalid", "connects(Planted)", "DeviceChecksTest.get")) {
            assertTrue(failure.message, part in failure.message)
        }
    }

    @Test fun aTestThatTakesTheSelectorAwayFails() {
        val recorder = ProxySelector.getDefault()
        val failures = failures { ProxySelector.setDefault(null) }
        ProxySelector.setDefault(recorder)
        assertTrue(failures.single().message, "proxy selector" in failures.single().message)
    }

    @Test fun everyKindOfTestClassRunsWithTheChecks() {
        val builder = CheckedRunnerBuilder()
        listOf(
            // The runner of AndroidJUnit4, of the parameters, of the many runs, and none.
            DeviceChecksTest::class.java,
            ScreenMatrixTest::class.java,
            RepeatedDeviceTests::class.java,
            BrokenAnswersTest::class.java
        ).forEach { assertTrue(it.name, builder.runnerForClass(it) is CheckedRunner) }
        assertNull("No test class", builder.runnerForClass(OpenTuneApp::class.java))
        val arguments = InstrumentationRegistry.getArguments()
        assertEquals(CheckedRunnerBuilder::class.java.name, arguments.getString("runnerBuilder"))
        assertTrue(instrumentation is DeviceTestRunner)
    }
}
