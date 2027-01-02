package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.AnswerLostException
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * A TIDAL with two accounts whose saved songs and playlists change as the requests ask. It can
 * lose the connection, refuse a change, lose the answer to one and hold answers back, which it
 * then sends in the reverse order. Every song and playlist carries the number of its account.
 */
internal class HealthyTidal(sessions: SessionStore) : Interceptor {
    class Playlist(var title: String, val songs: MutableList<String>, var version: Int = 0)

    class Account(val number: String) {
        /** The saved songs, the newest one first. */
        val saved = mutableListOf<String>()
        val playlists = LinkedHashMap<String, Playlist>()
        private var made = 0

        fun songs() = (1..SONGS).map { "${number}0$it" }

        fun add(title: String, songs: List<String> = emptyList()): String {
            val id = "p$number-${++made}"
            playlists[id] = Playlist(title, songs.toMutableList())
            return id
        }

        fun save(song: String, on: Boolean) {
            if (!on) {
                saved.remove(song)
            } else if (song !in saved) {
                saved.add(0, song)
            }
        }
    }

    /** A change that the app asked for and that was made. */
    data class Change(val account: String, val kind: String, val what: String, val value: String)

    var accounts = fresh()
        private set

    private fun fresh() = listOf("1", "2").associateWith { number ->
        Account(number).apply {
            // More than a page, so that the list of the saved songs arrives in two parts.
            saved.addAll((1..FILLERS).map { "${number}${1000 + it}" })
        }
    }

    val changes = CopyOnWriteArrayList<Change>()

    /** The saved songs whose change was made and whose answer was lost. */
    val lost = CopyOnWriteArrayList<Pair<String, String>>()

    /** The changes of saved songs whose refusal reached the app. */
    val refused = CopyOnWriteArrayList<Refusal>()

    /** How many requests have arrived, so that a refusal can be told from a later choice. */
    val asked = AtomicInteger()

    /** A [change] that was refused, which arrived as the request of the number [asked]. */
    data class Refusal(val change: Change, val asked: Int)

    /** The requests of an account that name something of the other one. */
    val mixed = CopyOnWriteArrayList<String>()

    @Volatile var down = false

    /** How many of the next changes are refused, and how many lose their answer. */
    val refusals = AtomicInteger()
    val losses = AtomicInteger()

    /** Holds every answer back until [release]. */
    @Volatile var holding = false
    private class Held {
        val answer = CountDownLatch(1)
        val sent = CountDownLatch(1)
    }

    private val held = CopyOnWriteArrayList<Held>()
    private val running = AtomicInteger()

    fun waiting() = "running=${running.get()} held=${held.map { it.answer.count }}"

    /** Runs once, after the first part of the saved songs was answered. */
    @Volatile var afterPart: (() -> Unit)? = null

    /** How many of the next reads are refused. */
    val refusedReads = AtomicInteger()

    /** The requests that arrived. */
    val arrived = AtomicInteger()

    /** Whether no request is on its way, without the ones whose answers are held. */
    val quiet get() = running.get() == held.count { it.answer.count > 0 }

    var client = clientOf(sessions)
        private set
    private var sessions = sessions

    private fun clientOf(sessions: SessionStore) = TidalClient(
        { ClientIdentity("test-client", "test-secret") },
        sessions,
        answeringClient(this),
        apiBase = "https://tidal.invalid/v1/",
        authBase = "https://tidal.invalid/oauth/",
        apiBaseV2 = "https://tidal.invalid/v2/"
    )

    fun startAgain(sessions: SessionStore) {
        this.sessions = sessions
        client = clientOf(sessions)
    }

    fun startOver() {
        release()
        accounts = fresh()
        changes.clear()
        refused.clear()
        lost.clear()
        mixed.clear()
        down = false
        refusals.set(0)
        losses.set(0)
        refusedReads.set(0)
        afterPart = null
    }

    suspend fun signIn(number: String) {
        val login = client.beginPkce()
        client.completePkce(login, "tidal://login/auth?code=$number&state=${login.state}")
    }

    /** Sends the answers that were held, the last one first. */
    fun release() {
        holding = false
        for (one in held.toList().asReversed()) {
            one.answer.countDown()
            check(one.sent.await(LIMIT, TimeUnit.SECONDS)) { "A held answer is not sent" }
        }
        held.clear()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        running.incrementAndGet()
        var one: Held? = null
        try {
            val request = chain.request()
            if (down) throw IOException("No connection")
            val number = asked.incrementAndGet()
            val (code, body, tag, refusal) = synchronized(this) { answer(request) }
            val lost = request.method != "GET" && code == OK && take(losses)
            if (lost) noteLost()
            if (holding && SIGN_IN.none { it in request.url.encodedPath }) {
                val waiting = Held().also { one = it }
                held += waiting
                arrived.incrementAndGet()
                // A call that is cancelled ends at once, as one on a connection does.
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT)
                while (!waiting.answer.await(1, TimeUnit.MILLISECONDS)) {
                    if (chain.call().isCanceled()) {
                        held -= waiting
                        break
                    }
                    check(System.nanoTime() < end) { "An answer is held for too long" }
                }
            } else {
                arrived.incrementAndGet()
            }
            if (chain.call().isCanceled()) throw IOException("Canceled")
            if (lost) throw AnswerLostException(IOException("Connection reset"))
            // The app knows of a refusal only once its answer arrives.
            refusal?.let { refused += Refusal(it, number) }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message("Answer").apply { if (tag != null) header("ETag", tag) }
                .body(body.toString().toResponseBody(null)).build()
        } finally {
            running.decrementAndGet()
            one?.takeIf { it.answer.count > 0 }?.let { held -= it }
            one?.sent?.countDown()
        }
    }

    private fun noteLost() {
        val change = changes.lastOrNull() ?: return
        if (change.kind == "save" || change.kind == "unsave") lost += change.account to change.what
    }

    private fun take(count: AtomicInteger) = count.getAndUpdate { maxOf(0, it - 1) } > 0

    private data class Answer(
        val code: Int,
        val body: JSONObject,
        val tag: String? = null,
        val refusal: Change? = null
    )

    private fun song(id: String) = JSONObject().put("id", id.toLong()).put("title", "Song $id")
        .put("artist", JSONObject().put("id", 1).put("name", "Artist")).put("duration", 200)

    private fun page(items: List<Any>, request: Request): Answer {
        val offset = request.url.queryParameter("offset")?.toInt() ?: 0
        val limit = request.url.queryParameter("limit")?.toInt() ?: items.size
        return Answer(
            OK,
            JSONObject().put("items", JSONArray(items.drop(offset).take(limit)))
                .put("totalNumberOfItems", items.size)
        )
    }

    private fun playlist(account: Account, id: String, it: Playlist) = JSONObject()
        .put("uuid", id).put("title", it.title).put("numberOfTracks", it.songs.size)
        .put("creator", JSONObject().put("id", account.number.toInt()))

    private fun form(request: Request, name: String): String {
        val body = request.body as FormBody
        return (0 until body.size).first { body.name(it) == name }.let(body::value)
    }

    private fun none(code: Int = NOT_FOUND) = Answer(code, JSONObject())

    private fun answer(request: Request): Answer {
        val path = request.url.encodedPath.replace(Regex("^/(v1|v2)/"), "").trimStart('/')
        if (path.startsWith("oauth/")) {
            val code = form(request, "code")
            return Answer(
                OK,
                JSONObject().put("access_token", "token-$code").put("refresh_token", "r-$code")
                    .put("expires_in", 3_600)
            )
        }
        val number = request.header("Authorization")?.removePrefix("Bearer token-").orEmpty()
        val account = accounts[number] ?: return none(UNAUTHORIZED)
        val parts = path.split('/')
        val changes = request.method != "GET"
        if (changes && take(refusals)) return refuse(number, parts, request)
        if (!changes && path != "sessions" && take(refusedReads)) return none(FORBIDDEN)
        return when {
            path == "sessions" -> Answer(
                OK,
                JSONObject().put("userId", number.toInt()).put("countryCode", "US")
            )

            parts[0] == "users" -> {
                if (parts[1] != number) mixed += "$number asks for $path"
                library(account, parts.drop(2), request)
            }

            parts[0] == "playlists" -> list(account, parts.drop(1), request)

            else -> page(emptyList(), request)
        }
    }

    private fun refuse(number: String, parts: List<String>, request: Request): Answer {
        if (parts.getOrNull(2) != "favorites" ||
            parts.getOrNull(3) != "tracks"
        ) {
            return none(REFUSED)
        }
        val on = request.method == "POST"
        val song = if (on) form(request, "trackIds") else parts[4]
        return Answer(
            REFUSED,
            JSONObject(),
            refusal = Change(number, if (on) "save" else "unsave", song, "")
        )
    }

    private fun library(account: Account, parts: List<String>, request: Request): Answer {
        val kind = parts.getOrNull(1)
        return when {
            parts[0] == "favorites" && kind == "tracks" && request.method == "GET" -> {
                val answer = page(
                    account.saved.map {
                        JSONObject().put("item", song(it)).put("created", DAY)
                    },
                    request
                )
                // A probe asks for one song only, and is no part of the list.
                if (request.url.queryParameter("limit") == "100") {
                    val meanwhile = afterPart
                    afterPart = null
                    meanwhile?.invoke()
                }
                answer
            }

            parts[0] == "favorites" && kind == "tracks" -> {
                val on = request.method == "POST"
                val id = if (on) form(request, "trackIds") else parts[2]
                check(account, id)
                if (!on && id !in account.saved) return none()
                account.save(id, on)
                made(account, if (on) "save" else "unsave", id)
            }

            parts[0] == "playlistsAndFavoritePlaylists" -> page(
                account.playlists.map { (id, it) ->
                    JSONObject().put("playlist", playlist(account, id, it))
                },
                request
            )

            parts[0] == "playlists" && request.method == "POST" -> {
                val title = form(request, "title")
                val id = account.add(title)
                changes += Change(account.number, "create", id, title)
                Answer(OK, playlist(account, id, account.playlists.getValue(id)))
            }

            else -> page(emptyList(), request)
        }
    }

    private fun check(account: Account, id: String) {
        val other = id.removePrefix("p").take(1) != account.number
        if (other) mixed += "${account.number} names $id"
    }

    private fun made(account: Account, kind: String, what: String, value: String = ""): Answer {
        changes += Change(account.number, kind, what, value)
        return Answer(OK, JSONObject())
    }

    private fun list(account: Account, parts: List<String>, request: Request): Answer {
        val id = parts[0]
        check(account, id)
        val list = account.playlists[id] ?: return none()
        val tag = "\"${list.version}\""
        if (parts.size == 1) {
            return when (request.method) {
                "GET" -> Answer(OK, playlist(account, id, list), tag)

                "DELETE" -> {
                    account.playlists.remove(id)
                    made(account, "delete", id)
                }

                else -> {
                    list.title = form(request, "title")
                    made(account, "rename", id, list.title)
                }
            }
        }
        if (request.method == "GET") {
            return page(
                list.songs.map { JSONObject().put("type", "track").put("item", song(it)) },
                request
            )
        }
        if (request.header("If-None-Match") != tag) return none(CHANGED)
        list.version++
        val place = parts.getOrNull(2)?.toInt()
        return when {
            place == null -> {
                val songs = form(request, "trackIds").split(',')
                songs.forEach { check(account, it) }
                list.songs.addAll(songs.filterNot { it in list.songs })
                made(account, "add", id, songs.joinToString(","))
            }

            place !in list.songs.indices -> none()

            request.method == "DELETE" -> made(account, "remove", id, list.songs.removeAt(place))

            else -> {
                val song = list.songs.removeAt(place)
                val to = form(request, "toIndex").toInt()
                list.songs.add(minOf(to, list.songs.size), song)
                made(account, "move", id, "$song $to")
            }
        }
    }

    companion object {
        const val SONGS = 5
        const val FILLERS = 100

        /** The requests of a sign-in, which are never held. */
        private val SIGN_IN = listOf("/oauth/", "/sessions")
        private const val OK = 200
        private const val REFUSED = 400
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private const val CHANGED = 412
        private const val LIMIT = 600L
        private const val DAY = "2026-01-01T00:00:00.000+0000"
    }
}
