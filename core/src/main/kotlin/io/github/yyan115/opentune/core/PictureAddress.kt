package io.github.yyan115.opentune.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where a picture may come from: a server of TIDAL or a file of the phone. A backup can name any
 * address, and a server learns the internet address of the phone that asks it, so every load of a
 * picture asks here first.
 */
object PictureAddress {
    private val files = setOf("file", "content", "android.resource")
    private val loopback = Regex("localhost|::1|127(\\.\\d{1,3}){3}")

    fun allowed(address: String): Boolean {
        if (address.substringBefore(':', "").lowercase() in files) return true
        val url = address.toHttpUrlOrNull() ?: return false
        return url.isHttps && (url.host == "tidal.com" || url.host.endsWith(".tidal.com"))
    }

    /** Whether the server of [address] is the phone itself, where the tests have theirs. */
    fun ofThisPhone(address: String): Boolean =
        address.toHttpUrlOrNull()?.let { loopback.matches(it.host) } == true
}
