package io.github.yyan115.opentune

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import org.junit.rules.ExternalResource

/**
 * Keeps the requests of the app on the phone while a test runs, for a run in which nobody chooses
 * what is pressed. A client asks the default proxy selector for the way to each new server: OkHttp,
 * which carries the requests of the app, the player and the image loader, and HttpURLConnection.
 * The way to the fake servers of the phone stays open. The way to every other server leads to a
 * port of the phone that nobody listens on, so the app sees a server that cannot be reached.
 * [asked] is told the host and the class of the app that asked for it. The selector that was the
 * default before hears every question too, because the checks that every device test passes see the
 * servers there (see [ConnectionRecorder]). Its answers do not count.
 *
 * A client keeps the selector that was the default when it was built, so the rule has to run before
 * the app builds its clients, and [holds] says whether a client has this one. HttpURLConnection
 * tries the direct way after a proxy that does not answer, so the run of the Monkey closes the
 * network of the app in the firewall of the emulator as well (see scripts/monkey_holder.sh).
 */
class OnlyThisPhone(private val asked: (host: String, by: String) -> Unit) : ExternalResource() {
    private var before: ProxySelector? = null

    private val selector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            uri?.let { before?.select(it) }
            val host = uri?.host.orEmpty().removeSurrounding("[", "]")
            if (host in phone) return listOf(Proxy.NO_PROXY)
            asked(host, caller())
            return listOf(nowhere)
        }

        override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) = Unit
    }

    /** Whether a client that was built with [client] as its selector goes through this rule. */
    fun holds(client: ProxySelector): Boolean = client === selector

    /**
     * The class of the app that made the request, without its package, or "a library". It is the
     * outermost one on the stack, because the client of the app has steps of the app in between.
     */
    private fun caller(): String = Throwable().stackTrace.map { it.className }.filter {
        it.startsWith(PACKAGE)
    }.map { it.substringAfterLast('.').substringBefore('$') }.lastOrNull {
        it != OnlyThisPhone::class.java.simpleName
    } ?: "a library"

    override fun before() {
        before = ProxySelector.getDefault()
        ProxySelector.setDefault(selector)
    }

    override fun after() = ProxySelector.setDefault(before)

    companion object {
        /** An address of the phone at which no server listens, for an answer that needs one. */
        const val CLOSED = "https://127.0.0.1:1/"
        private const val PACKAGE = "io.github.yyan115.opentune."
        private val phone = setOf("localhost", "127.0.0.1", "::1")
        private val nowhere = Proxy(
            Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved("127.0.0.1", 1)
        )
    }
}
