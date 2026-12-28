package io.github.yyan115.opentune.core

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.net.UnknownHostException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No unit test asks a server outside of this computer. The root build file sends a request to any
 * other address to a port on which nothing listens, for every test task.
 */
class NoOutsideServerTest {
    private fun ways(address: String) = ProxySelector.getDefault().select(URI(address)).map {
        val to = it.address() as InetSocketAddress?
        Triple(it.type(), to?.hostString, to?.port)
    }

    @Test fun anAddressOutsideThisComputerLeadsToAPortOnWhichNothingListens() {
        val addresses = listOf(
            "https://api.github.com/",
            "https://api.listenbrainz.org/",
            "https://api.tidal.com/v1/",
            "http://192.0.2.1/"
        )
        for (address in addresses) {
            val closed = Triple(Proxy.Type.HTTP, "127.0.0.1", 1)
            assertEquals(address, listOf(closed), ways(address))
        }
    }

    @Test fun aServerOnThisComputerIsAskedItself() {
        val here = listOf("http://localhost:8080/", "http://127.0.0.1:8080/", "http://a.test/")
        for (address in here) {
            assertEquals(address, listOf(Triple(Proxy.Type.DIRECT, null, null)), ways(address))
        }
    }

    @Test fun aRequestOfAClientToAnOutsideServerFailsOnThisComputer() {
        val request = Request.Builder().url("https://api.github.com/").build()
        val failure = runCatching { OkHttpClient().newCall(request).execute().close() }
            .exceptionOrNull()
        assertTrue("$failure", failure is IOException && "127.0.0.1" in failure.toString())
    }

    @Test fun noNameServerIsAsked() {
        val failure = runCatching { InetAddress.getByName("api.github.com") }.exceptionOrNull()
        assertTrue("$failure", failure is UnknownHostException)
        // A name server has a name for this address. Without one the address stays as it is.
        val address = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
        assertEquals("8.8.8.8", address.hostName)
    }
}
