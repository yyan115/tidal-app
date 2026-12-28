package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * A stand-in for TIDAL with an account for each number, for the unit tests. It answers inside the
 * HTTP client, so that it needs no server. Everything that it sends for an account names the
 * number of that account, and the token of a request says which account it is.
 */
class TwoListeners(private val sessions: SessionStore = InMemory()) : Interceptor {
    /** The requests that arrived, each as the number of its account and its path. */
    val log = CopyOnWriteArrayList<String>()

    /** The requests whose path holds this text wait for their answer until it is empty. */
    @Volatile var held = ""

    val client = TidalClient(
        { ClientIdentity("test-client", "test-secret") },
        sessions,
        OkHttpClient.Builder().addInterceptor(this).build(),
        apiBase = "https://tidal.invalid/v1/",
        authBase = "https://tidal.invalid/oauth/",
        apiBaseV2 = "https://tidal.invalid/v2/"
    )

    /** Signs in with the account [number], the way the browser hands the answer to the app. */
    suspend fun signIn(number: String) {
        val login = client.beginPkce()
        client.completePkce(login, "tidal://login/auth?code=$number&state=${login.state}")
    }

    /** Loses the session without a sign-out, as a phone does whose keystore lost the key. */
    fun loseSession() = sessions.clear()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        val number = request.header("Authorization")?.removePrefix("Bearer token-").orEmpty()
        log += "$number $path"
        while (held.isNotEmpty() && held in path) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            Thread.sleep(5)
        }
        val body = when {
            path.startsWith("/oauth/") -> {
                val form = request.body as FormBody
                val code = (0 until form.size).first { form.name(it) == "code" }.let(form::value)
                """{"access_token":"token-$code","refresh_token":"r","expires_in":3600}"""
            }

            path.endsWith("/sessions") -> """{"userId":$number,"countryCode":"US"}"""

            "/pages/" in path -> """{"id":"page","title":"Page of $number","rows":[]}"""

            path.endsWith(
                "favorites/tracks"
            ) -> list("""{"id":${number}01,"title":"Song of $number"}""")

            path.endsWith(
                "favorites/albums"
            ) -> list("""{"id":${number}02,"title":"Album of $number"}""")

            else -> """{"items":[],"totalNumberOfItems":0}"""
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
            .message("OK").body(body.toResponseBody(null)).build()
    }

    private fun list(item: String) = """{"items":[{"item":$item}],"totalNumberOfItems":1}"""

    private class InMemory : SessionStore {
        @Volatile private var session: Session? = null
        override fun read() = session
        override fun write(session: Session) {
            this.session = session
        }
        override fun clear() {
            session = null
        }
    }
}
