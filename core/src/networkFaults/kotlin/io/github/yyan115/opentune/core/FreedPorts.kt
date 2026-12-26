package io.github.yyan115.opentune.core

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Makes the sockets of a client that give their ports back as soon as they are closed. A connection
 * that ends in the usual way keeps a port for a minute, and the tables of faults open hundreds of
 * connections in a second. Without these sockets the system has no port left after about 28,000
 * cases, and no other server can start.
 */
object FreedPorts : SocketFactory() {
    override fun createSocket(): Socket = Socket().apply { setSoLinger(true, 0) }

    override fun createSocket(host: String, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: InetAddress, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, local: InetAddress, from: Int): Socket =
        createSocket().apply { bind(InetSocketAddress(local, from)) }
            .apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, from: Int): Socket =
        createSocket().apply { bind(InetSocketAddress(local, from)) }
            .apply { connect(InetSocketAddress(host, port)) }
}
