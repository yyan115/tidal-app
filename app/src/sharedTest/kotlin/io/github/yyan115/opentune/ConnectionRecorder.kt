package io.github.yyan115.opentune

import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * Decides where every connection goes that a client of the process plans. A client asks the default
 * proxy selector for the route of each new connection: OkHttp, which carries the requests of the
 * app, the player and the image loader, and HttpURLConnection, which the player of the music videos
 * uses. The recorder stands in the place of the default selector.
 * - A connection to a server of the test goes there.
 * - A connection to a host of [standIns] goes to them.
 * - A connection to any other host is written into [servers]. A test that may reach real servers
 *   gets the route of [previous], the selector that was there. In every other test the way ends on
 *   the device, so that nothing leaves it. The client of Android would go around a proxy that it
 *   cannot reach, so it gets one that refuses it, see [StandInServers.refusal].
 *
 * It has to be in place before the app creates its clients, because a client keeps the selector
 * that was the default when it was built.
 */
class ConnectionRecorder(
    private val previous: ProxySelector?,
    private val servers: SeenServers,
    private val standIns: StandInServers? = null
) : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
        val host = uri?.let(::host)?.let(AllowedServers::normalize)
        if (host == null || AllowedServers.isTestServer(host)) return usual(uri)
        if (!servers.realOnes && standIns != null && host in standIns.hosts) {
            return listOf(standIns.proxy)
        }
        servers.note(host, SeenServers.Way.CONNECTION)
        return when {
            servers.realOnes -> usual(uri)
            standIns != null && isClientOfAndroid() -> listOf(standIns.refusal)
            else -> listOf(StandInServers.CLOSED)
        }
    }

    private fun isClientOfAndroid() =
        Throwable().stackTrace.any { it.className.startsWith("com.android.okhttp.") }

    private fun usual(uri: URI?) = previous?.select(uri) ?: listOf(Proxy.NO_PROXY)

    // An address with a name that is no name of a host, such as my_server, has no host in Java.
    private fun host(uri: URI): String? =
        uri.host ?: uri.authority?.substringAfterLast('@')?.substringBeforeLast(':')

    override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) {
        previous?.connectFailed(uri, address, failure)
    }
}
