package io.github.yyan115.opentune

import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Writes down the host of every connection that a client of the process plans to open. A client
 * asks the default proxy selector for the route of each new connection: OkHttp, which carries the
 * requests of the app, the player and the image loader, and HttpURLConnection, which the default
 * data source of Media3 uses. The recorder stands in the place of the default selector and passes
 * every question on to the selector that was there, so no route changes.
 *
 * It exists in the test app only. It has to be installed before the app creates its clients,
 * because a client keeps the selector that was the default when it was built. A socket that is
 * opened directly does not pass the selector, and NetworkRulesTest forbids one in the app.
 */
class ConnectionRecorder(
    private val previous: ProxySelector?,
    private val listenerHost: () -> String? = { null }
) : ProxySelector() {
    /**
     * One planned connection. [listener] is the scrobbling server that the listener had typed when
     * it was planned, and [where] is the code that asked for it.
     */
    class Seen(val host: String, val listener: String?, val thread: String, val where: List<String>)

    private val seen = ConcurrentLinkedQueue<Seen>()

    override fun select(uri: URI?): List<Proxy> {
        if (uri != null) record(uri)
        return previous?.select(uri) ?: listOf(Proxy.NO_PROXY)
    }

    override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) {
        previous?.connectFailed(uri, address, failure)
    }

    private fun record(uri: URI) {
        val host = uri.host ?: uri.authority?.substringAfterLast('@')?.substringBeforeLast(':')
            ?: return
        seen.add(
            Seen(
                AllowedServers.normalize(host),
                runCatching { listenerHost() }.getOrNull(),
                Thread.currentThread().name,
                Throwable().stackTrace.map(StackTraceElement::toString).filter { line ->
                    ignored.none { prefix -> line.startsWith(prefix) }
                }.take(WHERE_LINES)
            )
        )
    }

    /** The connections since the last call, in the order that they were planned. */
    fun take(): List<Seen> = generateSequence { seen.poll() }.toList()

    /**
     * The connections since the last call, by what the app may do. [offences] go to hosts that it
     * may not use: not a test server, not on the list and not the scrobbling server of the
     * listener. [remote] go to hosts of the list, which means a server outside the test. A host is
     * named once.
     */
    class Outcome(val offences: List<Seen>, val remote: List<Seen>)

    fun outcome(): Outcome {
        val outside = take().filterNot { AllowedServers.isTestServer(it.host) }
        val (allowed, offences) = outside.partition {
            AllowedServers.connects(it.host, it.listener)
        }
        return Outcome(offences.distinctBy { it.host }, allowed.distinctBy { it.host })
    }

    /** The offences of [outcome]. */
    fun offences(): List<Seen> = outcome().offences

    companion object {
        private const val WHERE_LINES = 8
        private val ignored = listOf(
            "java.",
            "javax.",
            "jdk.",
            "libcore.",
            "dalvik.",
            "com.android.",
            "okhttp3.internal.",
            "io.github.yyan115.opentune.ConnectionRecorder"
        )

        @Volatile private var installed: ConnectionRecorder? = null

        /**
         * Makes a recorder the default proxy selector of the process, once. Later calls return the
         * one that is there.
         */
        @Synchronized fun install(listenerHost: () -> String? = { null }): ConnectionRecorder =
            installed ?: ConnectionRecorder(ProxySelector.getDefault(), listenerHost).also {
                ProxySelector.setDefault(it)
                installed = it
            }

        /** The installed recorder, or null before [install]. */
        fun current(): ConnectionRecorder? = installed

        /** The text that fails a test which connected to [offences], or null for none. */
        fun report(offences: List<Seen>): String? {
            if (offences.isEmpty()) return null
            val text = StringBuilder(
                "The test connected to hosts that are not on the list of allowed servers " +
                    "(AllowedServers.kt):"
            )
            offences.forEach { seen ->
                text.append("\n  ${seen.host} (thread ${seen.thread}) from")
                seen.where.forEach { text.append("\n    $it") }
            }
            return text.toString()
        }
    }
}
