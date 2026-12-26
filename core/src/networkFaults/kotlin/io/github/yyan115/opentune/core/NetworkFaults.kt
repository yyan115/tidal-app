package io.github.yyan115.opentune.core

import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer

/**
 * The ways in which the connection to a server goes wrong. Each is a column of a table of faults.
 */
enum class NetworkFault(val label: String) {
    REFUSED("connection refused"),
    CUT_BEFORE_ANSWER("cut before the answer"),
    CUT_IN_BODY("cut in the middle of the body"),
    NO_ANSWER("no answer within the timeout"),
    SLOW_BODY("slow body"),
    SERVER_ERROR("status 500"),
    RATE_LIMIT("status 429"),
    NOT_JSON("body that is no JSON")
}

/** What a call did. */
sealed class Outcome {
    class Returned(val value: String) : Outcome()
    class Failed(val error: Throwable) : Outcome()
}

/** What a call must do under a fault. */
sealed class Expect {
    /** The call ends with an IOException, which the app shows as a lost connection. */
    data object Connection : Expect()

    /**
     * The call ends with a [ServiceException] with this problem, which has the text that the app
     * shows, and with this status when one is given.
     */
    class Refusal(val problem: Problem, val status: Int? = null) : Expect()

    /** The call ends in any way but a result. */
    data object Failure : Expect()

    /** The call returns what it returns without the fault. */
    data object Unchanged : Expect()

    /** The call may end in any way, and the row checks what it leaves behind. */
    data object Anything : Expect()

    /** What is wrong with [outcome], or null when it is what this expects. */
    fun complaint(outcome: Outcome, unchanged: String?): String? = when {
        this is Anything -> null

        this is Unchanged && outcome is Outcome.Returned && outcome.value == unchanged -> null

        this is Unchanged -> "expected the result without the fault, got ${show(outcome)}"

        outcome !is Outcome.Failed -> "expected a failure, got ${show(outcome)}"

        this is Failure -> null

        this is Connection && outcome.error is IOException -> null

        this is Refusal && outcome.error is ServiceException &&
            (status == null || outcome.error.status == status) &&
            outcome.error.problem == problem && outcome.error.message.orEmpty().isNotBlank() -> null

        else -> "expected ${wanted()}, got ${show(outcome)}"
    }

    private fun wanted() = when (this) {
        is Connection -> "an IOException"
        is Refusal -> "a ServiceException with the problem $problem"
        is Failure -> "a failure"
        is Unchanged -> "the same result"
        is Anything -> "anything"
    }

    private fun show(outcome: Outcome) = when (outcome) {
        is Outcome.Returned -> "the result ${outcome.value.take(80)}"
        is Outcome.Failed -> "${outcome.error.javaClass.simpleName}: ${outcome.error.message}"
    }
}

/** The good answer to a request that a row makes before the request that gets the fault. */
class Reply(val body: String, val etag: String? = null)

/**
 * The address of a request. The notation is that of the script of the service check, which finds
 * the requests of the client in its source: "GET v1 albums/{}/credits", where "{}" stands for any
 * one part of the path. A path that starts with a slash is the whole path: "POST /1/submit".
 */
class FaultRoute(notation: String) {
    private val method = notation.substringBefore(' ')
    private val path: Regex

    init {
        val rest = notation.substringAfter(' ')
        val full = if (rest.startsWith("/")) {
            rest
        } else {
            val (version, template) = rest.split(' ', limit = 2)
            (if (version == "auth") "/oauth/" else "/$version/") + template
        }
        path = Regex(full.split("{}").joinToString("[^/]+") { Regex.escape(it) })
    }

    fun matches(request: RecordedRequest) =
        request.method == method && path.matches(request.requestUrl!!.encodedPath)
}

/** What a call of a row works with: the server, a client that fits the fault, and the fault. */
class Wire(val server: FaultServer, val http: OkHttpClient, val fault: NetworkFault?)

/** What a call returned or how it failed, and what is wrong with what it left behind. */
class Done(val outcome: Outcome, val left: String? = null)

/**
 * One row of a table of faults: a call and the request of it that gets the fault. [aim] is the
 * notation of that request, and [serve] gives its good answer. [others] answers the requests that
 * the call makes before it. [expect] overrides what the call must do under a fault, and [base] says
 * it for the other faults. [covers] lists the faults that this row is tried with. A row leaves one
 * out only while the app ends that call in a wrong way, and the change that cures the app puts it
 * back. [act] makes the call.
 */
class FaultRow(
    val name: String,
    val aim: String,
    private val serve: (RecordedRequest) -> MockResponse,
    private val others: Map<String, Reply> = emptyMap(),
    private val expect: Map<NetworkFault, Expect> = emptyMap(),
    private val base: (NetworkFault) -> Expect = NetworkFaults::jsonApi,
    val covers: Set<NetworkFault> = NetworkFault.entries.toSet(),
    val act: (Wire) -> Done
) {
    private val route = FaultRoute(aim)
    private val before = others.mapKeys { FaultRoute(it.key) }

    fun aims(request: RecordedRequest) = route.matches(request)

    /** The good answer to [request], or null for a request that the row does not expect. */
    fun answer(request: RecordedRequest): MockResponse? {
        if (aims(request)) return serve(request)
        val reply = before.entries.firstOrNull { it.key.matches(request) }?.value ?: return null
        val answer = MockResponse().setBody(reply.body)
        reply.etag?.let { answer.addHeader("ETag", it) }
        return answer
    }

    /** What the call must do under [fault]. */
    fun expectation(fault: NetworkFault): Expect = expect[fault] ?: base(fault)

    override fun toString() = name
}

/**
 * A server of one case. [answer] gives the good answer to a request, or null for a request that
 * the case does not expect. A request for which [aimedAt] is true gets [fault] put into its answer.
 * With [cutAt], a body that is cut is cut after that many bytes and not in the middle.
 */
class FaultServer(
    private val fault: NetworkFault?,
    private val aimedAt: (RecordedRequest) -> Boolean,
    private val answer: (RecordedRequest) -> MockResponse?,
    private val cutAt: Int? = null
) : AutoCloseable {
    private val server = promptServer()
    private val base: HttpUrl
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** The requests that the case does not expect. */
    val strays = CopyOnWriteArrayList<String>()

    /** The length of the body of the last good answer to a request that was aimed at. */
    @Volatile var aimedSize = 0L
        private set

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val good = answer(request) ?: run {
                    strays += "${request.method} ${request.path}"
                    return MockResponse().setResponseCode(404)
                }
                if (!aimedAt(request)) return good
                aimedSize = good.getBody()?.size ?: 0L
                return when {
                    fault == null -> good

                    fault == NetworkFault.CUT_IN_BODY && cutAt != null ->
                        Cuts.cut(good, cutAt)

                    else -> NetworkFaults.shape(fault, good)
                }
            }
        }
        server.start()
        base = server.url("/")
        // Nothing listens at the address any more, which is what a refused connection is.
        if (fault == NetworkFault.REFUSED) server.shutdown()
    }

    /** The address of [path] on this server. */
    fun url(path: String): String = base.resolve(path)!!.toString()

    /** How many requests arrived that [fault] was put into. */
    val aimed get() = requests.count(aimedAt)

    override fun close() = server.shutdown()
}

/** The cuts of a body: where a connection that breaks off in the middle of it breaks. */
object Cuts {
    private const val SHORT_RUN = 4
    private const val ALL_LENGTHS_UP_TO = 2_000
    private const val ENDS = 50
    private const val SAMPLES = 300

    /** Whether the run is the full sweep of the night, which tries every length of a cut. */
    val fullSweep = System.getenv("FAULT_SWEEP") == "full"

    /** [good] with its first [length] bytes sent and then the connection closed. */
    fun cut(good: MockResponse, length: Int): MockResponse {
        val body = good.getBody()!!
        val whole = body.size
        return MockResponse().setStatus(good.status).setHeaders(good.headers)
            .setBody(Buffer().write(body.readByteString().substring(0, length)))
            .setHeader("Content-Length", whole)
            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
    }

    /**
     * The lengths at which a body of [size] bytes is cut: a few in a run of a pull request, and in
     * the full sweep every length of a short body and the ends and a spread of a long one.
     */
    fun lengths(size: Int): List<Int> = when {
        size <= 1 -> listOf(0)

        !fullSweep -> listOf(0, 1, size / SHORT_RUN, size - 1).distinct()

        size <= ALL_LENGTHS_UP_TO -> (0 until size).toList()

        else -> {
            val spread = (0 until SAMPLES).map { it * size / SAMPLES }
            ((0 until ENDS) + (size - ENDS until size) + spread).distinct()
        }
    }
}

object NetworkFaults {
    private const val PAGE = "<html><body>Log in to use this network.</body></html>"
    private const val ERROR = """{"status":500,"userMessage":"Something went wrong"}"""
    private const val SLOW_PARTS = 4L
    private const val SLOW_PERIOD_MS = 150L
    private const val NO_ANSWER_TIMEOUT_MS = 300L
    private const val SLOW_TIMEOUT_MS = 450L
    private const val TIMEOUT_MS = 5_000L
    private const val CUT_SWEEP_SECONDS = 300L

    /** The good answer of a server that always sends [body]. */
    fun reply(body: String): (RecordedRequest) -> MockResponse = { MockResponse().setBody(body) }

    /** [good] as it arrives under [fault]. */
    fun shape(fault: NetworkFault, good: MockResponse): MockResponse = when (fault) {
        NetworkFault.REFUSED -> good

        NetworkFault.CUT_BEFORE_ANSWER ->
            good.setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

        NetworkFault.CUT_IN_BODY ->
            good.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)

        NetworkFault.NO_ANSWER -> good.setSocketPolicy(SocketPolicy.NO_RESPONSE)

        NetworkFault.SLOW_BODY -> good.throttleBody(
            maxOf(1L, (good.getBody()?.size ?: 0L) / SLOW_PARTS),
            SLOW_PERIOD_MS,
            TimeUnit.MILLISECONDS
        )

        NetworkFault.SERVER_ERROR -> MockResponse().setResponseCode(500).setBody(ERROR)

        NetworkFault.RATE_LIMIT ->
            MockResponse().setResponseCode(429).setHeader("Retry-After", "30").setBody(ERROR)

        NetworkFault.NOT_JSON -> MockResponse().setHeader("Content-Type", "text/html").setBody(PAGE)
    }

    /**
     * What an API of JSON answers must do under [fault], for a call that has no rule of its own.
     */
    fun jsonApi(fault: NetworkFault): Expect = when (fault) {
        NetworkFault.REFUSED, NetworkFault.CUT_BEFORE_ANSWER, NetworkFault.CUT_IN_BODY,
        NetworkFault.NO_ANSWER -> Expect.Connection

        NetworkFault.SLOW_BODY -> Expect.Unchanged

        NetworkFault.SERVER_ERROR -> Expect.Refusal(Problem.HTTP_SERVER, 500)

        NetworkFault.RATE_LIMIT -> Expect.Refusal(Problem.HTTP_RATE_LIMIT, 429)

        NetworkFault.NOT_JSON -> Expect.Refusal(Problem.UNREADABLE_RESPONSE, 502)
    }

    /**
     * A client whose timeouts fit [fault]: a wait for an answer that never comes ends at once, and
     * a body that takes longer than the timeout in all, but never stops for that long, passes. The
     * client does not send a request again by itself, so that a count of the requests that arrived
     * is a count of the tries of the code under test.
     */
    fun client(fault: NetworkFault?): OkHttpClient = OkHttpClient.Builder()
        .socketFactory(FreedPorts)
        .retryOnConnectionFailure(false)
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(
            when (fault) {
                NetworkFault.NO_ANSWER -> NO_ANSWER_TIMEOUT_MS
                NetworkFault.SLOW_BODY -> SLOW_TIMEOUT_MS
                else -> TIMEOUT_MS
            },
            TimeUnit.MILLISECONDS
        ).build()

    /** What a call returned or how it failed. */
    fun attempt(block: () -> Any?): Outcome = try {
        Outcome.Returned(show(block()))
    } catch (error: Throwable) {
        Outcome.Failed(error)
    }

    /**
     * A value as text, so that two results can be compared. A track holds the time that it was
     * made, which is left out.
     */
    fun show(value: Any?): String = when (value) {
        is Collection<*> -> value.joinToString(prefix = "[", postfix = "]") { show(it) }
        else -> value.toString().replace(Regex("addedAt=\\d+"), "addedAt=0")
    }

    /** Makes the call of [row] on a client of its own, whose connections close after it. */
    private fun act(row: FaultRow, server: FaultServer, fault: NetworkFault? = null): Done {
        val http = client(fault)
        try {
            return row.act(Wire(server, http, fault))
        } finally {
            http.connectionPool.evictAll()
        }
    }

    /** What is wrong with the row under [fault], or null. */
    fun check(row: FaultRow, fault: NetworkFault, sweep: Sweep, cutAt: Int? = null): String? {
        val unchanged = if (row.expectation(fault) is Expect.Unchanged) withoutFault(row) else null
        val server = sweep.own(FaultServer(fault, row::aims, row::answer, cutAt))
        try {
            val done = act(row, server, fault)
            return row.expectation(fault).complaint(done.outcome, unchanged)
                ?: done.left
                ?: strayOrMissing(row, fault, server)
        } finally {
            sweep.release(server)
        }
    }

    private fun strayOrMissing(row: FaultRow, fault: NetworkFault, server: FaultServer) = when {
        fault != NetworkFault.REFUSED && server.aimed == 0 -> "${row.aim} was never sent"
        server.aimed > 1 -> "${row.aim} was sent ${server.aimed} times"
        server.strays.isNotEmpty() -> "requests that the row does not know: ${server.strays}"
        else -> null
    }

    private fun withoutFault(row: FaultRow): String? =
        FaultServer(null, row::aims, row::answer).use { server ->
            (act(row, server).outcome as? Outcome.Returned)?.value
        }

    /** The cases of [rows] under [fault] that went wrong, one line for each. */
    fun problems(rows: List<FaultRow>, fault: NetworkFault): List<String> = Sweep().use { sweep ->
        sweep.run(rows.filter { fault in it.covers }.map { it.name to { check(it, fault, sweep) } })
    }

    /** The cases that go wrong when the body of a row is cut at the lengths of [Cuts.lengths]. */
    fun cutProblems(rows: List<FaultRow>): List<String> = Sweep().use { sweep ->
        val cases = rows.filter { NetworkFault.CUT_IN_BODY in it.covers }.flatMap { row ->
            val size = FaultServer(null, row::aims, row::answer).use { server ->
                act(row, server)
                server.aimedSize.toInt()
            }
            Cuts.lengths(size).map { length ->
                "${row.name} cut after $length of $size bytes" to
                    { check(row, NetworkFault.CUT_IN_BODY, sweep, length) }
            }
        }
        sweep.run(cases, seconds = CUT_SWEEP_SECONDS)
    }

    /** The rows that do not work without a fault, which would make every fault look the same. */
    fun problemsWithoutFault(rows: List<FaultRow>): List<String> = Sweep().use { sweep ->
        sweep.run(
            rows.map { row ->
                row.name to {
                    val server = sweep.own(FaultServer(null, row::aims, row::answer))
                    val done = act(row, server)
                    when {
                        done.outcome is Outcome.Failed -> "failed: ${describe(done.outcome)}"
                        done.left != null -> done.left
                        server.aimed != 1 -> "sent its request ${server.aimed} times"
                        server.strays.isNotEmpty() -> "sent ${server.strays}, not known to the row"
                        else -> null
                    }
                }
            }
        )
    }

    private fun describe(outcome: Outcome) = (outcome as? Outcome.Failed)?.error.toString()
}

/**
 * Runs the cases of a table at the same time, so that the waits of the cases that time out add up
 * to one wait. A case that has not ended after [seconds] counts as hung.
 */
class Sweep : AutoCloseable {
    private val owned = CopyOnWriteArrayList<AutoCloseable>()

    /** Keeps [item] to close it when the sweep ends, also when the case that opened it hangs. */
    fun <T : AutoCloseable> own(item: T): T {
        owned += item
        return item
    }

    /** Closes [item] now, when its case has ended. */
    fun release(item: AutoCloseable) {
        owned -= item
        val _ = runCatching(item::close)
    }

    /** Runs the cases and gives one line for each case that went wrong. */
    fun run(cases: List<Pair<String, () -> String?>>, seconds: Long = 30): List<String> {
        val pool = Executors.newFixedThreadPool(cases.size.coerceIn(1, 128))
        try {
            val calls = cases.map { (_, body) -> Callable { body() } }
            val done = pool.invokeAll(calls, seconds, TimeUnit.SECONDS)
            return cases.indices.mapNotNull { index ->
                val name = cases[index].first
                if (done[index].isCancelled) {
                    "$name: did not end within $seconds s"
                } else {
                    try {
                        done[index].get()?.let { "$name: $it" }
                    } catch (error: ExecutionException) {
                        "$name: the test itself failed with ${error.cause}"
                    }
                }
            }
        } finally {
            close()
            pool.shutdownNow()
        }
    }

    /** Closes the items of the cases that hang, together, because each waits for its threads. */
    override fun close() {
        owned.map { item -> thread { val _ = runCatching(item::close) } }.forEach(Thread::join)
    }
}
