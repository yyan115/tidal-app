package io.github.yyan115.opentune

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Stands on the device for servers of other people, so that a test asks none of them. The app keeps
 * the real address and its own client: [ConnectionRecorder] sends the connection here as to a
 * proxy, the client asks for a tunnel to the server that it means, and this one answers under the
 * name of that server, with a [TestCertificate]. No name is looked up, and nothing leaves the
 * device.
 *
 * [usual] gives the answer of each host to a path. A test that is about such a server gives its own
 * answers in [answers].
 */
class StandInServers(private val usual: Map<String, (path: String) -> Answer>) {
    class Answer(val type: String, val body: ByteArray, val code: Int = 200)

    val hosts: Set<String> get() = usual.keys

    /** The answers of the test that runs. Null for a request leaves it to the usual answer. */
    @Volatile var answers: (host: String, path: String) -> Answer? = { _, _ -> null }

    /** The requests since the test began, as the host and the path. */
    val requests = CopyOnWriteArrayList<String>()

    val certificate by lazy { TestCertificate(hosts) }
    private val secured by lazy { certificate.serverSockets() }

    /** The way to this server. It starts with the first question for it. */
    val proxy: Proxy by lazy {
        val server = ServerSocket(0, WAITING, HERE)
        thread(isDaemon = true, name = NAME) {
            while (true) {
                val client = server.accept()
                thread(isDaemon = true, name = NAME) { serve(client) }
            }
        }
        Proxy(Proxy.Type.HTTP, InetSocketAddress(HERE, server.localPort))
    }

    /** Forgets what the test before asked for and answered. */
    fun startAgain() {
        answers = { _, _ -> null }
        requests.clear()
    }

    private fun serve(client: Socket) {
        try {
            client.use {
                val host = firstLine(client.getInputStream())
                    ?.substringAfter("CONNECT ", "")?.substringBefore(':')
                if (host !in hosts) return
                client.tcpNoDelay = true
                client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                val tunnel = secured.createSocket(client, host, client.port, true) as SSLSocket
                tunnel.useClientMode = false
                while (true) {
                    val request = firstLine(tunnel.getInputStream()) ?: return
                    tunnel.getOutputStream().write(answer(host.orEmpty(), request))
                }
            }
        } catch (_: IOException) {
            // The client has gone, for example because the song or the page that it was for has.
        }
    }

    private fun answer(host: String, request: String): ByteArray {
        val (method, path) = request.split(' ')
        requests += host + path
        val answer = if (method == "GET") {
            answers(host, path) ?: usual.getValue(host)(path)
        } else {
            Answer("text/plain", ByteArray(0), NOT_ALLOWED)
        }
        val head = "HTTP/1.1 ${answer.code} Test\r\nContent-Type: ${answer.type}\r\n" +
            "Content-Length: ${answer.body.size}\r\n\r\n"
        return head.toByteArray() + answer.body
    }

    /**
     * Reads a request without a body up to its end and gives its first line, or null when the
     * client has closed the connection. It reads no byte more, because the next one belongs to the
     * secured connection.
     */
    private fun firstLine(input: InputStream): String? {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0) return null
            text.append(next.toChar())
        }
        return text.substring(0, text.indexOf("\r\n"))
    }

    companion object {
        private const val NAME = "stand-in-servers"
        private const val WAITING = 50
        private const val NOT_ALLOWED = 405
        private val HERE = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))

        /** A way that ends on the device: nothing listens there, so the connection is refused. */
        val CLOSED = Proxy(Proxy.Type.HTTP, InetSocketAddress(HERE, 9))
    }
}
