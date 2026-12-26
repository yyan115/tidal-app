package io.github.yyan115.opentune.core

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ServerSocketFactory
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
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

    /** Whether a request with [method] for [target], a path with or without a query, goes here. */
    fun matches(method: String?, target: String?) =
        method == this.method && path.matches(target.orEmpty().substringBefore('?'))
}

/** What a call of a row works with: the server, the client of the app, and the fault. */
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

    /** Whether the request that gets the fault changes something at its server. */
    val changes = !aim.startsWith("GET ")

    fun aims(request: RecordedRequest) = route.matches(request.method, request.path)

    fun aims(request: Request) = route.matches(request.method, request.url.encodedPath)

    /** The good answer to [request], or null for a request that the row does not expect. */
    fun answer(request: RecordedRequest): MockResponse? {
        if (aims(request)) return serve(request)
        val reply = before.entries.firstOrNull { it.key.matches(request.method, request.path) }
            ?.value ?: return null
        val answer = MockResponse().setBody(reply.body)
        reply.etag?.let { answer.addHeader("ETag", it) }
        return answer
    }

    /** What the call must do under [fault]. */
    fun expectation(fault: NetworkFault): Expect = expect[fault] ?: base(fault)

    override fun toString() = name
}

/**
 * What connects the client and the server of a case: HTTP/2, which TIDAL speaks, or HTTP/1.1, and
 * the number of the addresses that the server has. TIDAL has four.
 */
class Line(val http2: Boolean = false, val addresses: Int = 1) : Dns {
    val protocols = listOf(if (http2) Protocol.H2_PRIOR_KNOWLEDGE else Protocol.HTTP_1_1)

    /** The name of a server with several addresses. All of them lead to this machine. */
    val host = SEVERAL.takeIf { addresses > 1 }

    override fun lookup(hostname: String): List<InetAddress> = if (hostname == SEVERAL) {
        (1..addresses).map { InetAddress.getByAddress(byteArrayOf(127, 0, 0, it.toByte())) }
    } else {
        Dns.SYSTEM.lookup(hostname)
    }

    private companion object {
        const val SEVERAL = "several-addresses.test"
    }
}

/**
 * The client of the app, see [AppHttp], for one case, and a watch on what goes through it. OkHttp
 * sends a request again by itself after some failures, so the times that the code under test asks
 * for the request that gets the fault, [asked], and the times that the client sends it, [sent], are
 * two counts. With [patienceMs] the client waits that long for the next byte of that request, and
 * it waits as long as the app does for every other one.
 */
class WatchedClient(row: FaultRow, patienceMs: Int? = null, private val line: Line = Line()) :
    AutoCloseable {
    private val asks = AtomicInteger()
    private val sends = AtomicInteger()

    @Volatile private var connection: Connection? = null
    val asked get() = asks.get()
    val sent get() = sends.get()
    val http: OkHttpClient = AppHttp.builder()
        .socketFactory(FreedPorts)
        .protocols(line.protocols)
        .dns(line)
        .eventListener(object : EventListener() {
            override fun connectionAcquired(call: Call, connection: Connection) {
                this@WatchedClient.connection = connection
            }
        })
        .addInterceptor { chain ->
            val request = chain.request()
            if (!row.aims(request)) return@addInterceptor chain.proceed(request)
            asks.incrementAndGet()
            val patient =
                patienceMs?.let { chain.withReadTimeout(it, TimeUnit.MILLISECONDS) } ?: chain
            patient.proceed(request)
        }
        .addNetworkInterceptor { chain ->
            if (row.aims(chain.request())) sends.incrementAndGet()
            chain.proceed(chain.request())
        }.build()

    /** Leaves a connection to [server] in the client that was used and waits for a request. */
    fun openConnection(server: FaultServer) {
        http.newCall(Request.Builder().url(server.url(FaultServer.OPENING)).build()).execute().use {
            it.body.string()
        }
    }

    /**
     * Waits until the end that the server put to the waiting connection has arrived. A client of
     * HTTP/2 reads its connection all the time and sees the end by itself.
     */
    fun awaitClosedConnection() {
        if (!line.http2) check(connection!!.socket().getInputStream().read() == -1)
    }

    /** Closes the connections that wait for a further request. */
    override fun close() = http.connectionPool.evictAll()
}

/** Makes the socket of a server and keeps the connections that it takes, to close them later. */
private class KeptConnections : ServerSocketFactory() {
    val open = CopyOnWriteArrayList<Socket>()

    override fun createServerSocket(): ServerSocket = object : ServerSocket() {
        override fun accept(): Socket = super.accept().apply {
            tcpNoDelay = true
            open += this
        }
    }

    override fun createServerSocket(port: Int) = createServerSocket(port, 0, null)

    override fun createServerSocket(port: Int, backlog: Int) =
        createServerSocket(port, backlog, null)

    override fun createServerSocket(port: Int, backlog: Int, address: InetAddress?) =
        createServerSocket().apply { bind(InetSocketAddress(address, port), backlog) }
}

/**
 * The server of one case. It answers the requests that [row] expects, and [shape] puts [fault] into
 * the good answer to the request that gets it.
 */
class FaultServer(
    private val row: FaultRow,
    private val fault: NetworkFault?,
    private val line: Line = Line(),
    private val shape: (MockResponse) -> MockResponse = { it }
) : AutoCloseable {
    private val connections = KeptConnections()
    private val server = promptServer().apply {
        serverSocketFactory = connections
        protocols = line.protocols
    }

    // Nothing listens at the address of a refused connection. The socket holds the port of the
    // address, so that no other server of the tests gets it.
    private val closedPort = if (fault == NetworkFault.REFUSED) {
        Socket().apply { bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)) }
    } else {
        null
    }
    private val base: HttpUrl
    private val arrivals = Semaphore(0)
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** The requests that the row does not expect. */
    val strays = CopyOnWriteArrayList<String>()

    /** The length of the body of the last good answer to a request that was aimed at. */
    @Volatile var aimedSize = 0L
        private set

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (row.aims(request)) arrivals.release()
                if (request.path == OPENING) return MockResponse()
                val good = row.answer(request) ?: run {
                    strays += "${request.method} ${request.path}"
                    return MockResponse().setResponseCode(404)
                }
                if (!row.aims(request)) return good
                aimedSize = good.getBody()?.size ?: 0L
                // The test server cuts the connection before an answer in HTTP/1.1 alone.
                if (line.http2 && fault == NetworkFault.CUT_BEFORE_ANSWER) hangUp()
                return if (fault == null) good else shape(good)
            }
        }
        if (line.addresses > 1) {
            server.start(InetAddress.getByAddress(ByteArray(4)), 0)
        } else {
            server.start()
        }
        val address = server.url("/").newBuilder()
        line.host?.let(address::host)
        closedPort?.let { address.port(it.localPort) }
        base = address.build()
    }

    /** Closes every connection that the server has taken. */
    fun hangUp() = connections.open.forEach(Socket::close)

    /** The address of [path] on this server. */
    fun url(path: String): String = base.resolve(path)!!.toString()

    /** How many requests arrived that [fault] was put into. */
    val aimed get() = requests.count(row::aims)

    /**
     * Waits until the request that gets the fault arrived [count] times. The server reads a request
     * when its thread gets its turn, and on a busy machine that can be after a client that waits
     * for a short time gave up.
     */
    fun awaitArrivals(count: Int) {
        arrivals.tryAcquire(count, ARRIVAL_SECONDS, TimeUnit.SECONDS)
    }

    override fun close() {
        closedPort?.close()
        server.shutdown()
    }

    companion object {
        /** The path of the request that opens a connection. It is no request of a row. */
        const val OPENING = "/opening"
        private const val ARRIVAL_SECONDS = 10L
    }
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

/**
 * One case of a table: [row] under [fault]. [shape] puts the fault into a good answer. For
 * [patienceMs] see [WatchedClient].
 */
class Trial(
    val row: FaultRow,
    val fault: NetworkFault,
    val name: String = row.name,
    val patienceMs: Int? = NetworkFaults.patience(fault),
    val shape: (MockResponse) -> MockResponse = { NetworkFaults.shape(fault, it) }
)

object NetworkFaults {
    private const val PAGE = "<html><body>Log in to use this network.</body></html>"
    private const val ERROR = """{"status":500,"userMessage":"Something went wrong"}"""
    private const val SLOW_PARTS = 4L
    private const val SLOW_PERIOD_MS = 150L
    private const val NO_ANSWER_PATIENCE_MS = 300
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
     * How long the client waits for the next byte of a request that gets [fault], or null for the
     * time of the app. With the time of the app, an answer that never comes would hold every run of
     * a pull request for 45 seconds. The run of the night waits as long as the app does.
     */
    fun patience(fault: NetworkFault): Int? =
        NO_ANSWER_PATIENCE_MS.takeIf { fault == NetworkFault.NO_ANSWER && !Cuts.fullSweep }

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

    /** What is wrong with the row of [trial] under its fault, or null. */
    private fun check(trial: Trial, sweep: Sweep): String? {
        val row = trial.row
        val expected = row.expectation(trial.fault)
        val unchanged = if (expected is Expect.Unchanged) {
            sweep.serve(FaultServer(row, null)) { server ->
                (act(row, server).first.outcome as? Outcome.Returned)?.value
            }
        } else {
            null
        }
        return sweep.serve(FaultServer(row, trial.fault, shape = trial.shape)) { server ->
            val (done, client) = act(row, server, trial.fault, trial.patienceMs)
            expected.complaint(done.outcome, unchanged)
                ?: done.left
                ?: miscount(trial, server, client)
        }
    }

    /** Makes the call of [row] and waits until [server] has read what the client sent. */
    private fun act(
        row: FaultRow,
        server: FaultServer,
        fault: NetworkFault? = null,
        patienceMs: Int? = null
    ): Pair<Done, WatchedClient> {
        WatchedClient(row, patienceMs).use { client ->
            val done = row.act(Wire(server, client.http, fault))
            server.awaitArrivals(client.sent)
            return done to client
        }
    }

    private fun miscount(trial: Trial, server: FaultServer, client: WatchedClient) = when {
        client.asked > 1 -> "${trial.row.aim} was asked for ${client.asked} times"

        trial.fault != NetworkFault.REFUSED && server.aimed == 0 ->
            "${trial.row.aim} was never sent"

        trial.row.changes && server.aimed > 1 ->
            "${trial.row.aim} changes something and arrived ${server.aimed} times"

        server.strays.isNotEmpty() -> "requests that the row does not know: ${server.strays}"

        else -> null
    }

    /** The cases of [rows] under [fault] that went wrong, one line for each. */
    fun problems(rows: List<FaultRow>, fault: NetworkFault): List<String> =
        problems(rows.filter { fault in it.covers }.map { Trial(it, fault) })

    /** The cases of [trials] that went wrong, one line for each. */
    fun problems(trials: List<Trial>): List<String> = Sweep().use { sweep ->
        sweep.run(trials.map { it.name to { check(it, sweep) } })
    }

    /** The cases that go wrong when the body of a row is cut at the lengths of [Cuts.lengths]. */
    fun cutProblems(rows: List<FaultRow>): List<String> = Sweep().use { sweep ->
        val trials = rows.filter { NetworkFault.CUT_IN_BODY in it.covers }.flatMap { row ->
            val size = sweep.serve(FaultServer(row, null)) { server ->
                val _ = act(row, server)
                server.aimedSize.toInt()
            }
            Cuts.lengths(size).map { length ->
                val name = "${row.name} cut after $length of $size bytes"
                Trial(row, NetworkFault.CUT_IN_BODY, name) { Cuts.cut(it, length) }
            }
        }
        sweep.run(trials.map { it.name to { check(it, sweep) } }, seconds = CUT_SWEEP_SECONDS)
    }

    /** The rows that do not work without a fault, which would make every fault look the same. */
    fun problemsWithoutFault(rows: List<FaultRow>): List<String> = Sweep().use { sweep ->
        sweep.run(
            rows.map { row ->
                row.name to {
                    sweep.serve(FaultServer(row, null)) { server ->
                        val (done, _) = act(row, server)
                        when {
                            done.outcome is Outcome.Failed -> "failed: ${describe(done.outcome)}"
                            done.left != null -> done.left
                            server.aimed != 1 -> "sent its request ${server.aimed} times"
                            server.strays.isNotEmpty() -> "sent also ${server.strays}"
                            else -> null
                        }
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

    /**
     * Runs [work] with [server] and closes the server then. The sweep closes it at its end when
     * the case hangs.
     */
    fun <T> serve(server: FaultServer, work: (FaultServer) -> T): T {
        owned += server
        try {
            return work(server)
        } finally {
            owned -= server
            val _ = runCatching(server::close)
        }
    }

    /** Runs the cases and gives one line for each case that went wrong. */
    fun run(
        cases: List<Pair<String, () -> String?>>,
        seconds: Long = if (Cuts.fullSweep) PATIENT_SECONDS else SECONDS
    ): List<String> {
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

    private companion object {
        const val SECONDS = 30L

        /** Longer than a call that waits for an answer as long as the app does. */
        const val PATIENT_SECONDS = 120L
    }
}
