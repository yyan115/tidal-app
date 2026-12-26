package io.github.yyan115.opentune.core

import java.net.URLDecoder
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals

/** The user id and the country of the recorded account, as the sanitizer makes them up. */
const val RECORDED_USER = "1000000001"
const val RECORDED_COUNTRY = "ZZ"

/**
 * An exchange with TIDAL that scripts/record_answers.py took from the real service: the request as
 * the app sends it, with a name in braces for each part that belongs to the account, and the
 * status, the ETag and the answer, with made-up text and dates (scripts/sanitize_fixture.py). The
 * table fixtures/recorded/index.json names the files and the tests that read them.
 */
class Recorded private constructor(val name: String, private val file: JSONObject) {
    val request: String = file.getString("request")
    val method: String = request.substringBefore(' ').takeUnless { it == "DYNAMIC" } ?: "GET"
    val status: Int = file.getInt("status")
    val etag: String? = file.optString("etag").takeIf(String::isNotEmpty)
    val body: String? = file.opt("body")?.toString()
    val form: String = file.optString("form")

    /** The answer as an object. */
    fun answer() = JSONObject(checkNotNull(body) { "$name has no answer" })

    /** The address that the app sends, with the parts of the account filled in by [values]. */
    fun target(vararg values: Pair<String, String>) =
        values.fold(file.getString("path")) { text, (name, value) ->
            text.replace("{$name}", value)
        }

    /** The value that the app sends in a field of the form. */
    fun field(name: String): String = form.split("&").map { it.split("=", limit = 2) }
        .first { it[0] == name }[1].let { URLDecoder.decode(it, "UTF-8") }

    /** The value of a parameter in the address that the app sends. */
    fun parameter(name: String): String = target().substringAfter('?').split("&")
        .map { it.split("=", limit = 2) }.first { it[0] == name }[1]
        .let { URLDecoder.decode(it, "UTF-8") }

    /**
     * The same exchange with the first [count] items of the answer. A request for one item of a
     * list is answered with the same kind of entry as a request for the whole list.
     */
    fun first(count: Int): Recorded {
        val copy = JSONObject(file.toString())
        val body = copy.getJSONObject("body")
        val items = body.getJSONArray("items")
        body.put("items", JSONArray((0 until minOf(count, items.length())).map { items.get(it) }))
        return Recorded("$name (first $count)", copy)
    }

    /**
     * The address of a page or a list as the app holds it, such as the link of a module, without
     * what the client adds to every request.
     */
    fun address(): String {
        val target = target().removePrefix("v1/")
        val query = target.substringAfter('?', "").split("&").filter {
            it.isNotEmpty() && it.substringBefore('=') !in ADDED
        }
        return target.substringBefore('?') +
            if (query.isEmpty()) "" else "?" + query.joinToString("&")
    }

    companion object {
        private val ADDED = setOf("countryCode", "locale", "deviceType", "offset", "limit")

        fun read(name: String) = Recorded(
            name,
            JSONObject(
                checkNotNull(Recorded::class.java.getResource("/fixtures/recorded/$name.json")) {
                    name
                }.readText()
            )
        )
    }
}

/** A request that the client sent. */
class Sent(
    val method: String,
    val target: String,
    val authorization: String?,
    val matched: String?,
    val form: String
)

/**
 * A TIDAL that answers with recorded exchanges, one for each request in order, and keeps the
 * requests. [assertSent] holds the next request to the request that was recorded with the answer:
 * the same method, the same address in the same order of parameters, and the same form.
 */
class Replay(
    vararg answers: Recorded,
    session: Session = Session("access", "refresh", Long.MAX_VALUE, RECORDED_USER, RECORDED_COUNTRY)
) {
    private class Memory(var value: Session?) : SessionStore {
        override fun read() = value
        override fun write(session: Session) {
            value = session
        }
        override fun clear() {
            value = null
        }
    }

    val sent = mutableListOf<Sent>()
    private val queue = ArrayDeque(answers.toList())
    private var checked = 0
    private val memory = Memory(session)
    val session get() = checkNotNull(memory.value)

    private val http = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val request = chain.request()
            val form = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            val query = request.url.encodedQuery?.let { "?$it" }.orEmpty()
            sent += Sent(
                request.method,
                request.url.encodedPath.removePrefix("/") + query,
                request.header("Authorization"),
                request.header("If-None-Match"),
                form
            )
            val answer = checkNotNull(queue.removeFirstOrNull()) {
                "The test has no answer for ${request.method} ${request.url.encodedPath}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(answer.status)
                .message("Recorded").apply { answer.etag?.let { header("ETag", it) } }
                .body((answer.body ?: "").toResponseBody("application/json".toMediaType())).build()
        }
    ).build()

    val client = TidalClient({ ClientIdentity("id", "secret") }, memory, http)

    /** Leaves out the next requests, which the test holds to something other than a recording. */
    fun skip(count: Int = 1) {
        checked += count
    }

    fun assertSent(recorded: Recorded, vararg values: Pair<String, String>) {
        val request = sent[checked++]
        assertEquals(recorded.name, recorded.method, request.method)
        val named = arrayOf("country" to RECORDED_COUNTRY, "user" to RECORDED_USER) + values
        assertEquals(recorded.name, recorded.target(*named), request.target)
        val form = values.fold(recorded.form) { text, (name, value) ->
            text.replace("{$name}", value)
        }
        assertEquals(recorded.name, form, request.form)
    }
}
