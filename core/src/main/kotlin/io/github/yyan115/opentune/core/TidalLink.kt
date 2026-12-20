package io.github.yyan115.opentune.core

import java.net.URI
import java.net.URISyntaxException

/** A link to a page of TIDAL, in the forms that the apps and the website of TIDAL write. */
data class TidalLink(val type: Type, val id: String) {
    enum class Type { TRACK, ALBUM, ARTIST, PLAYLIST, MIX, VIDEO }

    companion object {
        /** The addresses whose links the app opens. The manifest names the same ones. */
        val HOSTS = setOf("tidal.com", "listen.tidal.com")

        private val number = Regex("[0-9]{1,20}")
        private val uuid =
            Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val mix = Regex("[0-9A-Za-z_-]{8,64}")

        /**
         * The page that [address] names, or null when it is not a link to a song, album, artist,
         * playlist, mix or video of TIDAL.
         */
        fun parse(address: String): TidalLink? {
            val uri = try {
                URI(address.trim())
            } catch (unreadable: URISyntaxException) {
                //noinspection SilentCatch: text that is no address is no link of TIDAL, and the caller writes a link that it could not open
                return null
            }
            if (uri.scheme?.lowercase() != "https" && uri.scheme?.lowercase() != "http") return null
            if (uri.host?.lowercase()?.removePrefix("www.") !in HOSTS) return null
            var parts = uri.path.orEmpty().split('/').filter(String::isNotEmpty)
            if (parts.firstOrNull() == "browse") parts = parts.drop(1)
            // A link that was shared from an app ends in "u".
            if (parts.size > 2 && parts.last() == "u") parts = parts.dropLast(1)
            // A song may be named inside its album.
            if (parts.size == 4 && parts[0] == "album" && parts[2] == "track") parts = parts.drop(2)
            if (parts.size != 2) return null
            val (kind, id) = parts
            val type = when (kind) {
                "track" -> Type.TRACK
                "album" -> Type.ALBUM
                "artist" -> Type.ARTIST
                "playlist" -> Type.PLAYLIST
                "mix" -> Type.MIX
                "video" -> Type.VIDEO
                else -> return null
            }
            val shape = when (type) {
                Type.PLAYLIST -> uuid
                Type.MIX -> mix
                else -> number
            }
            return if (shape.matches(id)) TidalLink(type, id) else null
        }
    }
}
