package io.github.yyan115.opentune

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.ScrobbleServer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Fails a device test that made the app connect to a host that is neither a test server nor on the
 * list of allowed servers, and names the host with the code that asked for the connection.
 *
 * The recorder that it reads must be installed before the app starts (see [install]), so the
 * runner of the device tests does that and applies this check around every test.
 */
class AllowedServersCheck : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val failure = runCatching { base.evaluate() }.exceptionOrNull()
                val problem = problem(description.displayName)?.let(::AssertionError)
                if (failure != null) {
                    problem?.let(failure::addSuppressed)
                    throw failure
                }
                if (problem != null) throw problem
            }
        }

    companion object {
        /**
         * Starts the recorder. The scrobbling server that the listener typed is an allowed host
         * while it is set.
         */
        fun install() {
            ConnectionRecorder.install {
                val app = InstrumentationRegistry.getInstrumentation()
                    .targetContext.applicationContext as? OpenTuneApp
                app?.settings?.state?.value?.scrobbleServer?.let(ScrobbleServer::address)
                    ?.toHttpUrlOrNull()?.host
            }
        }

        /**
         * What the connections since the last call say: null when every one was allowed, or the
         * text of the failure. A connection to a host of the list is a connection to a real
         * server, which a test with fake servers should not make, so [test] gets a line in the log
         * of the device for it.
         */
        fun problem(test: String): String? {
            val outcome = ConnectionRecorder.current()?.outcome() ?: return null
            if (outcome.remote.isNotEmpty()) {
                Log.i(TAG, "$test connected to: ${outcome.remote.joinToString { it.host }}")
            }
            return ConnectionRecorder.report(outcome.offences)
        }

        private const val TAG = "AllowedServersCheck"
    }
}
