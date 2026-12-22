package io.github.yyan115.opentune

import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * Writes the host of every connection that a client of the process plans into [servers]. A client
 * asks the default proxy selector for the route of each new connection: OkHttp, which carries the
 * requests of the app, the player and the image loader, and HttpURLConnection, which the player of
 * the music videos uses. The recorder stands in the place of the default selector and passes every
 * question on to [previous], the selector that was there, so no route changes.
 *
 * It has to be in place before the app creates its clients, because a client keeps the selector
 * that was the default when it was built.
 */
class ConnectionRecorder(private val previous: ProxySelector?, private val servers: SeenServers) :
    ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
        uri?.let(::host)?.let { servers.note(it, SeenServers.Way.CONNECTION) }
        return previous?.select(uri) ?: listOf(Proxy.NO_PROXY)
    }

    // An address with a name that is no name of a host, such as my_server, has no host in Java.
    private fun host(uri: URI): String? =
        uri.host ?: uri.authority?.substringAfterLast('@')?.substringBeforeLast(':')

    override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) {
        previous?.connectFailed(uri, address, failure)
    }
}
