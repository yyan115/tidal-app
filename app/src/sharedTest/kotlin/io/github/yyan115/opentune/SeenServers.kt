package io.github.yyan115.opentune

import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The servers outside the test that the process reached, each with the code that asked for it. A
 * server of the test itself is left out. [listenerHost] gives the host of the scrobbling server
 * that the listener typed, while there is one.
 */
class SeenServers(private val listenerHost: () -> String? = { null }) {
    /** How the process reached a server. */
    enum class Way(val text: String) {
        CONNECTION("a connection"),
        PAGE("a page in the browser or in another app"),
        SOCKET("a socket without an HTTP client")
    }

    /** One server. [moment] is the test that ran, and [where] is the code that asked for it. */
    class Seen(
        val host: String,
        val way: Way,
        val allowed: Boolean,
        val moment: String,
        val thread: String,
        val where: List<String>
    )

    private val seen = ConcurrentLinkedQueue<Seen>()

    /** What runs now. The text of a failure names it, because work can go on after a test. */
    @Volatile var moment = "before the first test"

    /** Writes down that the code which runs now reaches [host]. */
    fun note(host: String, way: Way) {
        val name = AllowedServers.normalize(host)
        if (AllowedServers.isTestServer(name)) return
        val allowed = when (way) {
            Way.CONNECTION -> AllowedServers.connects(name, runCatching(listenerHost).getOrNull())
            Way.PAGE -> AllowedServers.links(name)
            Way.SOCKET -> false
        }
        val where = Throwable().stackTrace.map(StackTraceElement::toString)
            .filter { line -> machinery.none(line::startsWith) }.take(WHERE_LINES)
        seen.add(Seen(name, way, allowed, moment, Thread.currentThread().name, where))
    }

    /**
     * The servers since the last call, in the order in which they were reached. Each one is there
     * once, and once more when it was allowed for a part of the time only.
     */
    fun take(): List<Seen> = generateSequence { seen.poll() }
        .distinctBy { Triple(it.host, it.way, it.allowed) }.toList()

    companion object {
        private const val WHERE_LINES = 8

        /** What stands between the code that asked and the place that saw it. */
        private val machinery = listOf(
            "java.",
            "javax.",
            "jdk.",
            "sun.",
            "libcore.",
            "dalvik.",
            "android.os.StrictMode",
            "android.net.TrafficStats",
            "com.android.",
            "okhttp3.internal.",
            "org.junit.",
            "androidx.test.",
            "io.github.yyan115.opentune.SeenServers.",
            "io.github.yyan115.opentune.ConnectionRecorder."
        )

        /** The text of a failure for the ones of [servers] that are not allowed, null for none. */
        fun problem(servers: List<Seen>): String? =
            servers.filterNot { it.allowed }.takeIf { it.isNotEmpty() }?.joinToString(
                separator = "",
                prefix = "Servers that are not on the list of AllowedServers:"
            ) { seen ->
                "\n  ${seen.host}: ${seen.way.text}, ${seen.moment}, thread ${seen.thread}, from" +
                    seen.where.ifEmpty { listOf("a thread that runs no code of the app") }
                        .joinToString("") { "\n    $it" }
            }
    }
}
