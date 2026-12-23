package io.github.yyan115.opentune

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A server that takes listens as ListenBrainz does. It keeps what arrived, each as the token and
 * the listens of one request, and [before] can hold an answer back.
 */
class ListensServer : AutoCloseable {
    class Arrived(val token: String, val listens: String)

    val arrived = CopyOnWriteArrayList<Arrived>()

    @Volatile var before: () -> Unit = {}

    private val socket = ServerSocket(0, BACKLOG, InetAddress.getLoopbackAddress())
    val address = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true, name = "listens") {
            try {
                while (true) {
                    val connection = socket.accept()
                    thread(isDaemon = true, name = "listens of one") {
                        connection.use(::answer)
                    }
                }
            } catch (closed: SocketException) {
                // The test is over.
                before = {}
            }
        }
    }

    private fun answer(connection: Socket) {
        val input = BufferedInputStream(connection.getInputStream())
        val headers = generateSequence { line(input) }.takeWhile(String::isNotEmpty).toList()
        fun header(name: String) = headers
            .firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()
        if (headers.isEmpty()) return
        val body = input.readNBytes(header("Content-Length")?.toInt() ?: 0)
        arrived += Arrived(header("Authorization").orEmpty(), String(body))
        before()
        connection.getOutputStream().write(
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray()
        )
    }

    private fun line(input: InputStream): String? {
        val text = StringBuilder()
        while (true) {
            val sign = input.read()
            if (sign < 0) return text.toString().ifEmpty { null }
            if (sign == '\n'.code) return text.toString().trimEnd('\r')
            text.append(sign.toChar())
        }
    }

    override fun close() = socket.close()

    private companion object {
        const val BACKLOG = 20
    }
}
