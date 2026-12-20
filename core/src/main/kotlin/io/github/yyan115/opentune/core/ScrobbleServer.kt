package io.github.yyan115.opentune.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The address of the server that receives the listens. A listener types it in the scrobbling
 * settings, and a backup names one as well. Both pass the same check, which is the one that
 * [ListenBrainzClient] makes before it sends anything.
 */
object ScrobbleServer {
    const val DEFAULT = "https://api.listenbrainz.org"

    /**
     * The address of a server of a text, without the spaces and the slashes at its end, or null
     * when the text is no address of a web server.
     */
    fun address(text: String): String? =
        text.trim().trimEnd('/').takeIf { it.toHttpUrlOrNull() != null }

    /**
     * What a restore does with the server that a backup names. [server] is the one to keep, and
     * [changed] says that it is another server than the current one, so that a token entered for
     * the current one does not belong to it. [refused] says that the text is no address.
     */
    class Restored(val server: String, val changed: Boolean, val refused: Boolean = false)

    /**
     * The server after a restore of a backup that names [named], on a phone that uses [current]. As
     * in the settings, a blank text is the default server. A text that is no address is not taken,
     * and [current] stays.
     */
    fun restored(current: String, named: String): Restored {
        val server = named.trim().ifBlank { DEFAULT }
        val address = address(server) ?: return Restored(current, false, true)
        val same = address(current)?.toHttpUrlOrNull() == address.toHttpUrlOrNull()
        return Restored(server, !same)
    }
}
