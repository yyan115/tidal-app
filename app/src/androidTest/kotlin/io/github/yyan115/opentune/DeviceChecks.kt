package io.github.yyan115.opentune

import android.app.Instrumentation
import android.content.Intent
import android.os.StrictMode
import android.util.Log
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.SeenServers.Way
import io.github.yyan115.opentune.core.ScrobbleServer
import java.net.ProxySelector
import java.util.concurrent.Executor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The checks that every device test passes. [DeviceTestRunner] starts them before the app, and
 * [CheckedRunner] asks for their result after each test.
 *
 * The app reaches no server that [AllowedServers] does not name. Three places see the servers:
 * - [ConnectionRecorder] sees each connection that an HTTP client plans.
 * - [Pages] sees each address that the app hands to the browser or to another app.
 * - StrictMode reports each socket that is opened without an HTTP client, as a library could do.
 *   It names the code and not the server.
 */
@UnstableApi
object DeviceChecks {
    private const val TAG = "DeviceChecks"

    /** The scrobbling server that the listener typed is allowed while it is set. */
    val servers = SeenServers { scrobbleHost() }

    private lateinit var instrumentation: Instrumentation

    private fun scrobbleHost(): String? {
        val app = instrumentation.targetContext.applicationContext as? OpenTuneApp
        return app?.settings?.state?.value?.scrobbleServer?.let(ScrobbleServer::address)
            ?.toHttpUrlOrNull()?.host
    }

    fun start(runner: Instrumentation) {
        instrumentation = runner
        ProxySelector.setDefault(ConnectionRecorder(ProxySelector.getDefault(), servers))
        runner.addMonitor(Pages())
        watchSockets()
    }

    fun testStarts(test: String) {
        servers.moment = "during $test"
    }

    /**
     * What is wrong after [test], or null. A connection to a host of the list goes to a real
     * server, which a test with a fake one does not need, so the log names it.
     */
    fun testEnds(test: String): String? {
        servers.moment = "after $test"
        val seen = servers.take()
        seen.filter { it.allowed }.takeIf { it.isNotEmpty() }?.let { real ->
            Log.i(TAG, "$test reached ${real.joinToString { "${it.host} (${it.way.text})" }}")
        }
        val blind = "Another proxy selector is the default, so nobody sees the connections"
            .takeIf { ProxySelector.getDefault() !is ConnectionRecorder }
        return (SeenServers.problem(seen) ?: blind)?.also { Log.e(TAG, "$test: $it") }
    }

    /** Sees the pages that the app opens outside itself. It answers none, so they open as usual. */
    private class Pages : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            val own = instrumentation.targetContext.packageName
            val address = intent.data?.takeIf { it.scheme in setOf("http", "https") }
            if (address != null && intent.`package` != own &&
                intent.component?.packageName != own
            ) {
                servers.note(address.host.orEmpty(), Way.PAGE)
            }
            return null
        }
    }

    private fun watchSockets() {
        // OkHttp, also as the test server, and the HttpURLConnection of Android.
        val clients = listOf("okhttp3.", "com.android.okhttp.")
        // Android hands the executor a task that takes the policy of the process away, calls the
        // listener and puts the policy back. A socket of another thread is not seen meanwhile, two
        // tasks at once can take the policy away for good, and on Android 10 the other thread ends
        // with an error. So the task never runs. The executor is called by the thread that opened
        // the socket, and its stack says the same as the report.
        val seen = Executor {
            val code = Throwable().stackTrace
            if (code.any { it.methodName == "onUntaggedSocket" } &&
                code.none { place -> clients.any(place.className::startsWith) }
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
