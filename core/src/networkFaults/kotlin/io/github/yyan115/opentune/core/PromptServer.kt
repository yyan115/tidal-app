package io.github.yyan115.opentune.core

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import javax.net.ServerSocketFactory
import okhttp3.mockwebserver.MockWebServer

/**
 * A test server that sends every answer at once. The plain server writes an answer in two steps,
 * and the system holds the second step back until the client has confirmed the first, which took
 * about 40 ms for every request of a test. A test with 500 requests ran for 22 seconds for that
 * reason, and for less than one second with this server.
 */
fun promptServer(): MockWebServer = MockWebServer().apply { serverSocketFactory = PromptSockets }

/** Server sockets whose connections do not wait to fill a packet. */
private object PromptSockets : ServerSocketFactory() {
    private class Prompt : ServerSocket() {
        override fun accept(): Socket = super.accept().apply { tcpNoDelay = true }
    }

    override fun createServerSocket(): ServerSocket = Prompt()

    override fun createServerSocket(port: Int): ServerSocket =
        Prompt().apply { bind(InetSocketAddress(port)) }

    override fun createServerSocket(port: Int, backlog: Int): ServerSocket =
        Prompt().apply { bind(InetSocketAddress(port), backlog) }

    override fun createServerSocket(port: Int, backlog: Int, address: InetAddress?): ServerSocket =
        Prompt().apply { bind(InetSocketAddress(address, port), backlog) }
}
