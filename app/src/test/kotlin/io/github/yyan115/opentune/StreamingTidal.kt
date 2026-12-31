package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.util.ReflectionHelpers

/**
 * A TIDAL that answers inside the HTTP client of the app. It names a file of its own for each song
 * and quality, so that a test sees which one the player reads. Every file holds [audio].
 */
@UnstableApi
class StreamingTidal(private val audio: ByteArray) : Interceptor {
    /** The requests for the address of a song, as "id quality". */
    val asked = CopyOnWriteArrayList<String>()

    /** The requests for the audio of a song, as "id quality". */
    val read = CopyOnWriteArrayList<String>()

    /** The songs that TIDAL offers with a content protection only. */
    @Volatile var protectedSongs = emptySet<String>()

    /** The songs of [protectedSongs] whose content protection is gone after one answer. */
    val protectedOnce = CopyOnWriteArraySet<String>()

    /** No request reaches a server, as on a network that gives nothing. */
    @Volatile var gone = false

    /** TIDAL does not answer, and the audio of an address that the app has is served still. */
    @Volatile var silent = false

    /** Gives [app] this TIDAL, for its requests and for the audio. */
    fun connect(app: OpenTuneApp) {
        val http = answeringClient(this)
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                SignedIn(),
                http,
                apiBase = "https://api.example.test/v1/"
            )
        )
    }

    private class SignedIn : SessionStore {
        private val session =
            Session("access", "refresh", System.currentTimeMillis() + 86_400_000, "9", "US")

        override fun read() = session

        override fun write(session: Session) = Unit

        override fun clear() = Unit
    }

    private fun address(song: String, quality: String): String {
        val manifest = JSONObject().put("mimeType", "audio/wav").put("codecs", "flac")
            .put("urls", JSONArray().put("https://audio.example.test/$quality/$song"))
        if (song in protectedSongs || protectedOnce.remove(song)) {
            manifest.put("encryptionType", "OLD_AES")
        }
        return JSONObject().put("assetPresentation", "FULL").put("audioQuality", quality)
            .put("manifestMimeType", "application/vnd.tidal.bts")
            .put("manifest", Base64.getEncoder().encodeToString("$manifest".toByteArray()))
            .toString()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        val forAddress = url.encodedPath.endsWith("playbackinfopostpaywall")
        if (gone || (silent && forAddress)) throw UnknownHostException("gone")
        val made = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .message("")
        if (forAddress) {
            val song = url.pathSegments[2]
            val quality = checkNotNull(url.queryParameter("audioquality"))
            asked += "$song $quality"
            return made.code(200).body(address(song, quality).toResponseBody()).build()
        }
        read += "${url.pathSegments[1]} ${url.pathSegments[0]}"
        val from = chain.request().header("Range")?.removePrefix("bytes=")?.substringBefore('-')
            ?.toInt() ?: 0
        return made.code(if (from == 0) 200 else 206)
            .header("Content-Range", "bytes $from-${audio.size - 1}/${audio.size}")
            .body(audio.copyOfRange(from, audio.size).toResponseBody())
            .build()
    }

    companion object {
        private const val FIRST_ID = 7_300_000

        /** [count] songs of TIDAL, of [seconds] each. */
        fun songs(count: Int, seconds: Int = 60, from: Int = 0) = List(count) {
            Track(
                "${FIRST_ID + from + it}",
                "Song ${from + it}",
                "Artist",
                "Album",
                durationMs = seconds * 1_000L
            )
        }
    }
}
