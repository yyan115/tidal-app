package io.github.yyan115.opentune

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.StrictMode
import android.util.Log
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import io.github.yyan115.opentune.SeenServers.Way
import io.github.yyan115.opentune.core.ScrobbleServer
import java.net.ProxySelector
import java.util.concurrent.Executor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.runner.Description

/**
 * Marks the tests that are made for the real servers. They run only with `-e liveAccount true`,
 * see [LiveAccount]. Every other test runs against servers on the device.
 */
@Target(AnnotationTarget.CLASS)
annotation class RealServers

/**
 * The checks that every device test passes. [DeviceTestRunner] starts them before the app, and
 * [CheckedRunner] asks for their result after each test.
 *
 * A device test reaches no real server. The servers that the app asks in almost every test, GitHub
 * for a new release and TIDAL for the covers, are the ones of [StandIns]. A connection to any other
 * server ends on the device, and the test fails. Only a test with [RealServers] reaches the servers
 * that [AllowedServers] names, and it fails for any other one. Three places see the servers:
 * - [ConnectionRecorder] sees each connection that an HTTP client plans, and decides where it goes.
 * - [Pages] sees each address that the app hands to the browser or to another app.
 * - StrictMode reports each socket that is opened without an HTTP client, as a library could do.
 *   It names the code and not the server.
 */
@UnstableApi
object DeviceChecks {
    private const val TAG = "DeviceChecks"

    /** The scrobbling server that the listener typed is allowed while it is set. */
    val servers = SeenServers { scrobbleHost() }

    /** The device on its side, or null in a run on one that stands upright. */
    internal var turned: TurnedScreen? = null

    private lateinit var instrumentation: Instrumentation

    private fun scrobbleHost(): String? {
        val app = instrumentation.targetContext.applicationContext as? OpenTuneApp
        return app?.settings?.state?.value?.scrobbleServer?.let(ScrobbleServer::address)
            ?.toHttpUrlOrNull()?.host
    }

    fun start(runner: Instrumentation) {
        instrumentation = runner
        TestTrust({ StandIns.servers.certificate.certificate }, LiveAccount::asked).install()
        ProxySelector.setDefault(
            ConnectionRecorder(ProxySelector.getDefault(), servers, StandIns.servers)
        )
        runner.addMonitor(Pages())
        watchSockets()
    }

    fun testStarts(test: Description) {
        turned?.turn()
        val realOnes = LiveAccount.asked() &&
            test.testClass?.isAnnotationPresent(RealServers::class.java) == true
        if (realOnes != servers.realOnes) {
            servers.realOnes = realOnes
            closeConnections()
        }
        servers.moment = "during ${test.displayName}"
        DisplayPicture.test = test.displayName
        StandIns.servers.startAgain()
    }

    /**
     * A client keeps its connections for the next request to the same name. After a change between
     * the real servers and the stand-ins, that request would go to the wrong one of the two.
     */
    @OptIn(DelicateCoilApi::class)
    private fun closeConnections() {
        (instrumentation.targetContext.applicationContext as OpenTuneApp)
            .http.connectionPool.evictAll()
        SingletonImageLoader.reset()
    }

    /** What is wrong after [test], or null. The log names the real servers that it reached. */
    fun testEnds(test: Description): String? {
        servers.moment = "after ${test.displayName}"
        val seen = servers.take()
        seen.filter { it.allowed && servers.realOnes }.takeIf { it.isNotEmpty() }?.let { real ->
            val names = real.joinToString { "${it.host} (${it.way.text})" }
            Log.i(TAG, "${test.displayName} reached $names")
        }
        val blind = "Another proxy selector is the default, so nobody sees the connections"
            .takeIf { ProxySelector.getDefault() !is ConnectionRecorder }
        return (SeenServers.problem(seen) ?: blind ?: turned?.problem)?.also {
            Log.e(TAG, "${test.displayName}: $it")
        }
    }

    /**
     * Sees the pages that the app opens outside itself. The browser and the other apps are not a
     * part of the test, and they would load the page from its real server. So the page opens only
     * in a test that may reach one, and the app is told that nobody chose anything in it.
     */
    private class Pages : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            val own = instrumentation.targetContext.packageName
            val address = intent.data?.takeIf { it.scheme in setOf("http", "https") }
            if (address == null || intent.`package` == own ||
                intent.component?.packageName == own
            ) {
                return null
            }
            servers.note(address.host.orEmpty(), Way.PAGE)
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                .takeIf { !servers.realOnes }
        }
    }

    private fun watchSockets() {
        // OkHttp, also as the test server, the HttpURLConnection of Android and the stand-ins.
        val known = listOf("okhttp3.", "com.android.okhttp.", StandInServers::class.java.name)
        // Android hands the executor a task that takes the policy of the process away, calls the
        // listener and puts the policy back. A socket of another thread is not seen meanwhile, two
        // tasks at once can take the policy away for good, and on Android 10 the other thread ends
        // with an error. So the task never runs. The executor is called by the thread that opened
        // the socket, and its stack says the same as the report.
        val seen = Executor {
            val code = Throwable().stackTrace
            if (code.any { it.methodName == "onUntaggedSocket" } &&
                code.none { place -> known.any(place.className::startsWith) }
            ) {
                servers.note("a server without a name", Way.SOCKET)
            }
        }
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder(StrictMode.getVmPolicy()).detectUntaggedSockets()
                .penaltyListener(seen) { }.build()
        )
    }
}
